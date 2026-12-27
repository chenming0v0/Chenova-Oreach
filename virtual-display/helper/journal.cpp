// SPDX-License-Identifier: AGPL-3.0-only
#include "journal.h"
#include <sddl.h>
#include <fstream>
#include <algorithm>
namespace vd {
void private_directory(const std::filesystem::path& p) {
    require(p.is_absolute(), "absolute_state_directory_required");
    HANDLE raw = nullptr;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &raw)) throw Error("process_token", GetLastError());
    Handle token(raw); DWORD bytes = 0;
    GetTokenInformation(raw, TokenUser, nullptr, 0, &bytes);
    std::vector<BYTE> buffer(bytes);
    if (!GetTokenInformation(raw, TokenUser, buffer.data(), bytes, &bytes)) throw Error("token_user", GetLastError());
    LPWSTR sid = nullptr;
    if (!ConvertSidToStringSidW(reinterpret_cast<TOKEN_USER*>(buffer.data())->User.Sid, &sid)) throw Error("user_sid", GetLastError());
    std::wstring acl = L"D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;FA;;;" + std::wstring(sid) + L")"; LocalFree(sid);
    PSECURITY_DESCRIPTOR sd = nullptr;
    if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(acl.c_str(), SDDL_REVISION_1, &sd, nullptr)) throw Error("state_acl", GetLastError());
    SECURITY_ATTRIBUTES sa{sizeof(sa), sd, FALSE};
    BOOL ok = CreateDirectoryW(p.c_str(), &sa); DWORD err = GetLastError();
    if (!ok && err != ERROR_ALREADY_EXISTS) { LocalFree(sd); throw Error("state_directory", err); }
    // 父目录由可信装配提供；拒绝重解析点，禁止把恢复记录放到共享目录。
    DWORD attr = GetFileAttributesW(p.c_str());
    require(attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) && !(attr & FILE_ATTRIBUTE_REPARSE_POINT), "state_directory_type");
    ok = SetFileSecurityW(p.c_str(), DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION, sd);
    LocalFree(sd); if (!ok) throw Error("state_directory_acl", GetLastError());
}
template<class T> static void append(std::vector<BYTE>& b, const T& value) {
    auto p = reinterpret_cast<const BYTE*>(&value); b.insert(b.end(), p, p + sizeof(T));
}
static void append_string(std::vector<BYTE>& b, const std::wstring& s) {
    append(b, static_cast<UINT>(s.size()));
    auto p = reinterpret_cast<const BYTE*>(s.data()); b.insert(b.end(), p, p + s.size() * sizeof(wchar_t));
}
void Journal::save(const std::filesystem::path& path, bool replace) const {
    std::vector<BYTE> data;
    append(data, UINT{0x37444456}); append(data, UINT{1});
    append(data, static_cast<UINT>(before.paths.size())); append(data, static_cast<UINT>(before.modes.size()));
    append(data, static_cast<UINT>(targets.size())); append_string(data, token); append_string(data, owned_monitor);
    for (auto& p : before.paths) append(data, p);
    for (auto& m : before.modes) append(data, m);
    for (auto& s : targets) append_string(data, s);
    auto temp = path; temp += L".pending";
    Handle file(CreateFileW(temp.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL | FILE_FLAG_WRITE_THROUGH, nullptr));
    if (file.value == INVALID_HANDLE_VALUE) throw Error("journal_open", GetLastError());
    DWORD written = 0;
    if (!WriteFile(file.value, data.data(), static_cast<DWORD>(data.size()), &written, nullptr) || written != data.size() || !FlushFileBuffers(file.value)) throw Error("journal_write", GetLastError());
    CloseHandle(file.value); file.value = nullptr;
    if (!MoveFileExW(temp.c_str(), path.c_str(), MOVEFILE_WRITE_THROUGH | (replace ? MOVEFILE_REPLACE_EXISTING : 0))) throw Error("journal_commit", GetLastError());
}
struct Reader {
    std::ifstream f;
    explicit Reader(const std::filesystem::path& p) : f(p, std::ios::binary) { require(bool(f), "journal_read"); }
    template<class T> T get() { T v{}; f.read(reinterpret_cast<char*>(&v), sizeof(v)); require(bool(f), "journal_truncated"); return v; }
    std::wstring text() {
        auto size = get<UINT>(); require(size < 32768, "journal_string_size"); std::wstring s(size, L'\0');
        f.read(reinterpret_cast<char*>(s.data()), size * sizeof(wchar_t)); require(bool(f), "journal_string"); return s;
    }
};
Journal Journal::load(const std::filesystem::path& path) {
    Reader r(path); require(r.get<UINT>() == 0x37444456 && r.get<UINT>() == 1, "journal_version");
    UINT np = r.get<UINT>(), nm = r.get<UINT>(), nt = r.get<UINT>();
    require(np <= 128 && nm <= 512 && nt <= 128, "journal_limits");
    Journal j; j.token = r.text(); j.owned_monitor = r.text();
    for (UINT i = 0; i < np; ++i) j.before.paths.push_back(r.get<DISPLAYCONFIG_PATH_INFO>());
    for (UINT i = 0; i < nm; ++i) j.before.modes.push_back(r.get<DISPLAYCONFIG_MODE_INFO>());
    for (UINT i = 0; i < nt; ++i) j.targets.push_back(r.text());
    require(r.f.peek() == std::char_traits<char>::eof(), "journal_trailing_data"); return j;
}
void Journal::restore(const std::filesystem::path& path, bool verified_owner) const {
    auto now = connected();
    require(std::find(now.begin(), now.end(), owned_monitor) == now.end(), "owned_monitor_still_present");
    require(now == targets, "recovery_target_set_changed");
    // 设备拔除通常由系统自动恢复；若用户已更改原显示设置则保留记录，不覆盖。
    require(verified_owner || same_existing(before, query()), "recovery_external_layout_conflict");
    if (!before.paths.empty()) apply(before);
    require(same_existing(before, query()), "restore_verification");
    if (!DeleteFileW(path.c_str())) throw Error("journal_remove", GetLastError());
}
}
