// SPDX-License-Identifier: AGPL-3.0-only
#include "session.h"
#include <iostream>
#include <utility>
namespace vd {
Session::Session(const std::filesystem::path& directory)
    : state(directory / L"restore.bin"), lock(CreateMutexW(nullptr, FALSE, L"Global\\OreachVdd77")) {
    require(lock.value != nullptr, "session_mutex");
    DWORD result = WaitForSingleObject(lock.value, 0);
    require(result == WAIT_OBJECT_0 || result == WAIT_ABANDONED, "virtual_display_busy");
    try {
        private_directory(directory);
        require(!std::filesystem::exists(state), "recovery_required");
    } catch (...) { ReleaseMutex(lock.value); throw; }
}
Session::~Session() {
    if (started) {
        try { stop(); } catch (const std::exception& e) { std::cerr << "recovery_required: " << e.what() << '\n'; }
    }
    if (lock.value) ReleaseMutex(lock.value);
}
Display Session::start(UINT width, UINT height, UINT hz, bool exclusive) {
    reject_existing_driver();
    super_screen = exclusive;
    journal.before = query();
    require(super_screen || !journal.before.paths.empty(), "physical_display_required");
    journal.targets = connected(); journal.token = guid();
    journal.save(state); started = true;
    device.create(journal.token);
    auto target = device.wait_target();
    journal.owned_monitor = monitor_name(target); journal.save(state, true);
    current = extend(journal.before, target, width, height, hz, super_screen);
    if (super_screen) active_topology = query();
    ready = true; return current;
}
bool Session::matches_active_topology(const Snapshot& topology) const {
    if (super_screen) return same_existing(active_topology, topology);
    return same_existing(journal.before, topology, journal.owned_monitor);
}
Display Session::resize(UINT width, UINT height, UINT hz) {
    require(started && device.handle, "no_active_session");
    auto rollback = query();
    require(matches_active_topology(rollback), "external_layout_conflict");
    // 不支持的模式在调用显示 API 前拒绝；失败保留当前会话及恢复句柄。
    try {
        auto resized = extend(journal.before, current.path, width, height, hz, super_screen);
        if (super_screen) active_topology = query();
        current = std::move(resized);
    }
    catch (...) { apply(rollback); throw; }
    return current;
}
std::string Session::status() const {
    require(started && device.handle, "no_active_session");
    auto topology = query();
    if (super_screen) require(matches_active_topology(topology), "external_layout_conflict");
    for (auto& d : displays(topology)) if (d.monitor == journal.owned_monitor)
        return "{\"schema_version\":1,\"state\":\"active\",\"mode\":" + json(std::string(super_screen ? "super_screen" : "extended_display")) +
            ",\"restore_handle\":" + json(journal.token) +
            ",\"device_instance_id\":" + json(device.instance()) + ",\"virtual_display\":true,\"display\":" + display_json(d) + '}';
    throw Error("owned_display_lost", ERROR_NOT_FOUND);
}
void Session::stop() {
    if (!started) return;
    // 在仍可枚举自有输出时检查外部变更；冲突时仍关闭自己的设备，保留日志待处理。
    bool unchanged = false;
    try { unchanged = !ready || matches_active_topology(query()); }
    catch (...) { device.close(); throw; }
    device.close();
    for (int retry = 0; retry < 100; ++retry) {
        auto names = connected();
        if (names == journal.targets) break;
        Sleep(200);
    }
    require(unchanged, "external_layout_conflict_after_remove");
    journal.restore(state, true); started = false;
}
void Session::recover(const std::filesystem::path& directory) {
    Handle lock(CreateMutexW(nullptr, FALSE, L"Global\\OreachVdd77")); require(lock.value != nullptr, "session_mutex");
    DWORD result = WaitForSingleObject(lock.value, 0);
    require(result == WAIT_OBJECT_0 || result == WAIT_ABANDONED, "virtual_display_busy");
    struct Unlock { HANDLE h; ~Unlock() { ReleaseMutex(h); } } unlock{lock.value};
    private_directory(directory); auto path = directory / L"restore.bin";
    if (!std::filesystem::exists(path)) return;
    reject_existing_driver(); Journal::load(path).restore(path);
}
}
