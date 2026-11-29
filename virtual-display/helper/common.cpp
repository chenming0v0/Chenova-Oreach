// SPDX-License-Identifier: AGPL-3.0-only
#include "common.h"
#include <objbase.h>
#include <sstream>
#include <iomanip>
namespace vd {
std::string utf8(const std::wstring& v) {
    if (v.empty()) return {};
    int n = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, v.data(), static_cast<int>(v.size()), nullptr, 0, nullptr, nullptr);
    require(n > 0, "utf8");
    std::string r(n, '\0');
    WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, v.data(), static_cast<int>(v.size()), r.data(), n, nullptr, nullptr);
    return r;
}
std::string json(const std::string& v) {
    std::ostringstream out; out << '"';
    for (unsigned char c : v) {
        if (c == '"' || c == '\\') out << '\\' << c;
        else if (c < 32) out << "\\u" << std::hex << std::setw(4) << std::setfill('0') << unsigned(c) << std::dec;
        else out << c;
    }
    out << '"'; return out.str();
}
std::string json(const std::wstring& v) { return json(utf8(v)); }
std::wstring guid() {
    GUID value{}; require(SUCCEEDED(CoCreateGuid(&value)), "guid");
    wchar_t text[40]{}; require(StringFromGUID2(value, text, 40) > 0, "guid_string"); return text;
}
bool same_luid(LUID a, LUID b) { return a.HighPart == b.HighPart && a.LowPart == b.LowPart; }
void normal_desktop() {
    auto input = OpenInputDesktop(0, FALSE, DESKTOP_READOBJECTS);
    if (!input) throw Error("interactive_desktop_required", GetLastError());
    wchar_t name[256]{}; DWORD needed = 0;
    BOOL ok = GetUserObjectInformationW(input, UOI_NAME, name, sizeof(name), &needed);
    CloseDesktop(input);
    require(ok && _wcsicmp(name, L"Default") == 0, "normal_desktop_required");
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
}
}
