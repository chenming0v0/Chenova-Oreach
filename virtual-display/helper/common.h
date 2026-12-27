// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <windows.h>
#include <string>
#include <vector>
#include <stdexcept>
#include <filesystem>
#include <cstdint>
#include <algorithm>
#include <tuple>
namespace vd {
struct Error : std::runtime_error {
    DWORD code;
    Error(const char* stage, DWORD value) : std::runtime_error(stage), code(value) {}
};
inline void check(LONG code, const char* stage) { if (code != ERROR_SUCCESS) throw Error(stage, code); }
inline void require(bool ok, const char* stage) { if (!ok) throw Error(stage, ERROR_INVALID_STATE); }
struct Handle {
    HANDLE value = nullptr;
    explicit Handle(HANDLE h = nullptr) : value(h) {}
    ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); }
    Handle(const Handle&) = delete;
    Handle& operator=(const Handle&) = delete;
};
std::string utf8(const std::wstring& value);
std::string json(const std::wstring& value);
std::string json(const std::string& value);
std::wstring guid();
void normal_desktop();
bool same_luid(LUID a, LUID b);
struct Snapshot {
    std::vector<DISPLAYCONFIG_PATH_INFO> paths;
    std::vector<DISPLAYCONFIG_MODE_INFO> modes;
};
struct Display {
    DISPLAYCONFIG_PATH_INFO path{};
    DISPLAYCONFIG_SOURCE_MODE mode{};
    std::wstring monitor, gdi, adapter;
    UINT dpi = 96;
};
Snapshot query(UINT flags = QDC_ONLY_ACTIVE_PATHS);
std::wstring monitor_name(const DISPLAYCONFIG_PATH_INFO& p);
std::wstring adapter_name(const DISPLAYCONFIG_PATH_INFO& p);
std::wstring gdi_name(const DISPLAYCONFIG_PATH_INFO& p);
std::vector<std::wstring> connected();
std::vector<Display> displays(const Snapshot& s);
std::string display_json(const Display& d);
std::string list_json();
std::string modes_json(const std::wstring& gdi);
bool same_existing(const Snapshot& a, const Snapshot& b, const std::wstring& excluded = L"");
void apply(const Snapshot& snapshot);
Display extend(const Snapshot& original, DISPLAYCONFIG_PATH_INFO target, UINT width, UINT height, UINT hz, bool super_screen = false);
}
