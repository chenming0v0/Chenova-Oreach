// SPDX-License-Identifier: GPL-3.0-only
#include "fixture.h"
#include <windows.h>
#include <thread>
#include <iostream>
#include <cwchar>
#include <cstdlib>

int renderer_smoke_original_main(int argc, wchar_t** argv);
namespace reorder {
void run_restore(const Fixture& fixture, const std::filesystem::path& output);
void run_stream_observation(const Fixture& fixture, const std::filesystem::path& output);
void ensure(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}
// 使用宽字符启动路径；FFmpeg 的输入输出参数保持 ASCII，兼容中文运行目录。
void cloud_process(const std::filesystem::path& exe, const std::vector<std::wstring>& args,
                   const std::filesystem::path& cwd, const std::filesystem::path& out,
                   const std::filesystem::path& err) {
    ensure(std::filesystem::is_regular_file(exe), "Missing bundled FFmpeg/ffprobe");
    std::wstring command = L"\"" + exe.wstring() + L"\"";
    for (const auto& arg : args) {
        ensure(arg.find(L'"') == std::wstring::npos, "Unexpected quote in fixture argument");
        command += L" \"" + arg + L"\"";
    }
    SECURITY_ATTRIBUTES security{sizeof(SECURITY_ATTRIBUTES), nullptr, TRUE};
    HANDLE stdout_file = CreateFileW(out.c_str(), GENERIC_WRITE, FILE_SHARE_READ, &security,
                                    CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    HANDLE stderr_file = CreateFileW(err.c_str(), GENERIC_WRITE, FILE_SHARE_READ, &security,
                                    CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    HANDLE input = CreateFileW(L"NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                               &security, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (stdout_file == INVALID_HANDLE_VALUE || stderr_file == INVALID_HANDLE_VALUE || input == INVALID_HANDLE_VALUE) {
        if (stdout_file != INVALID_HANDLE_VALUE) CloseHandle(stdout_file);
        if (stderr_file != INVALID_HANDLE_VALUE) CloseHandle(stderr_file);
        if (input != INVALID_HANDLE_VALUE) CloseHandle(input);
        throw std::runtime_error("Cannot open fixture process logs");
    }
    STARTUPINFOW startup{}; startup.cb = sizeof(startup); startup.dwFlags = STARTF_USESTDHANDLES;
    startup.hStdInput = input; startup.hStdOutput = stdout_file; startup.hStdError = stderr_file;
    PROCESS_INFORMATION child{};
    BOOL created = CreateProcessW(exe.c_str(), command.data(), nullptr, nullptr, TRUE,
                                  CREATE_NO_WINDOW, nullptr, cwd.c_str(), &startup, &child);
    CloseHandle(stdout_file); CloseHandle(stderr_file); CloseHandle(input);
    ensure(created != FALSE, "Cannot start fixture process");
    DWORD waited = WaitForSingleObject(child.hProcess, 60000), code = 1;
    if (waited != WAIT_OBJECT_0) {
        TerminateProcess(child.hProcess, 1);
        WaitForSingleObject(child.hProcess, 5000);
    }
    GetExitCodeProcess(child.hProcess, &code);
    CloseHandle(child.hThread); CloseHandle(child.hProcess);
    ensure(waited == WAIT_OBJECT_0 && code == 0, "Fixture process failed or timed out; inspect reorder logs");
}
}

int wmain(int argc, wchar_t** argv) {
    try {
        const wchar_t* github = _wgetenv(L"GITHUB_ACTIONS");
        const wchar_t* computer = _wgetenv(L"COMPUTERNAME");
        reorder::ensure(github && std::wcscmp(github, L"true") == 0 && computer &&
                        _wcsicmp(computer, L"hei1491") != 0, "Only a real GitHub Windows runner may run media");
        reorder::ensure(argc >= 3, "Usage: renderer_smoke fixture.h264 output [hardware] [audio]");
        HANDLE finished = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        reorder::ensure(finished != nullptr, "Cannot create regression deadline");
        // 包括 submit/cleanup 的硬截止时间；死锁使现有云端 renderer 步骤明确失败。
        std::thread watchdog([finished] {
            if (WaitForSingleObject(finished, 180000) != WAIT_OBJECT_0) {
                std::cerr << "Renderer/reorder regression timed out\n" << std::flush;
                TerminateProcess(GetCurrentProcess(), 1);
            }
        });
        int result = 1;
        try {
            result = renderer_smoke_original_main(argc, argv);
            if (result == 0) {
                wchar_t module[32768]{};
                auto length = GetModuleFileNameW(nullptr, module, 32768);
                reorder::ensure(length && length < 32768, "Cannot locate bundled fixture tools");
                auto output = std::filesystem::absolute(argv[2]) / "reorder";
                std::filesystem::create_directories(output);
                auto fixture = reorder::make_fixture(std::filesystem::path(module).parent_path(), output);
                reorder::run_bridge(fixture, output);
                // 固定上游的 SPS fixup 使用单参考帧；完整播放另验真实低延迟码流。
                auto low_delay = output / "low-delay";
                std::filesystem::create_directories(low_delay);
                auto streaming = reorder::make_fixture(std::filesystem::path(module).parent_path(), low_delay, false);
                reorder::run_sink(streaming, low_delay, false);
                reorder::run_sink(streaming, low_delay, true);
                reorder::run_restore(streaming, low_delay);
                reorder::run_stream_observation(streaming, low_delay);
            }
        } catch (const std::exception& error) {
            std::cerr << error.what() << '\n'; result = 1;
        }
        SetEvent(finished); watchdog.join(); CloseHandle(finished);
        return result;
    } catch (const std::exception& error) { std::cerr << error.what() << '\n'; return 1; }
}
