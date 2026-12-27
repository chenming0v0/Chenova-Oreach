// SPDX-License-Identifier: AGPL-3.0-only
#include "common.h"
#include <shellscalingapi.h>
#include <algorithm>
#include <sstream>
#include <set>
namespace vd {
Snapshot query(UINT flags) {
    for (int retry = 0; retry < 8; ++retry) {
        UINT np = 0, nm = 0;
        check(GetDisplayConfigBufferSizes(flags, &np, &nm), "display_sizes");
        if (np == 0) return {};
        Snapshot s; s.paths.resize(np); s.modes.resize(nm);
        LONG rc = QueryDisplayConfig(flags, &np, s.paths.data(), &nm, s.modes.data(), nullptr);
        if (rc == ERROR_INSUFFICIENT_BUFFER) continue;
        check(rc, "query_display"); s.paths.resize(np); s.modes.resize(nm); return s;
    }
    throw Error("display_topology_unstable", ERROR_RETRY);
}
std::wstring monitor_name(const DISPLAYCONFIG_PATH_INFO& p) {
    DISPLAYCONFIG_TARGET_DEVICE_NAME n{};
    n.header = {DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_NAME, sizeof(n), p.targetInfo.adapterId, p.targetInfo.id};
    check(DisplayConfigGetDeviceInfo(&n.header), "target_name"); return n.monitorDevicePath;
}
std::wstring adapter_name(const DISPLAYCONFIG_PATH_INFO& p) {
    DISPLAYCONFIG_ADAPTER_NAME n{};
    n.header = {DISPLAYCONFIG_DEVICE_INFO_GET_ADAPTER_NAME, sizeof(n), p.targetInfo.adapterId, p.targetInfo.id};
    check(DisplayConfigGetDeviceInfo(&n.header), "adapter_name"); return n.adapterDevicePath;
}
std::wstring gdi_name(const DISPLAYCONFIG_PATH_INFO& p) {
    DISPLAYCONFIG_SOURCE_DEVICE_NAME n{};
    n.header = {DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME, sizeof(n), p.sourceInfo.adapterId, p.sourceInfo.id};
    check(DisplayConfigGetDeviceInfo(&n.header), "source_name"); return n.viewGdiDeviceName;
}
std::vector<std::wstring> connected() {
    std::set<std::wstring> names;
    for (const auto& p : query(QDC_ALL_PATHS).paths)
        if (p.targetInfo.targetAvailable) names.insert(monitor_name(p));
    return {names.begin(), names.end()};
}
std::vector<Display> displays(const Snapshot& s) {
    std::vector<Display> result;
    for (const auto& p : s.paths) {
        if (!(p.flags & DISPLAYCONFIG_PATH_ACTIVE)) continue;
        require(p.sourceInfo.modeInfoIdx < s.modes.size(), "source_mode_missing");
        const auto& m = s.modes[p.sourceInfo.modeInfoIdx];
        require(m.infoType == DISPLAYCONFIG_MODE_INFO_TYPE_SOURCE, "source_mode_type");
        Display d{p, m.sourceMode, monitor_name(p), gdi_name(p), adapter_name(p)};
        POINT point{d.mode.position.x, d.mode.position.y};
        auto h = MonitorFromPoint(point, MONITOR_DEFAULTTONULL);
        UINT dy = 96; if (h) GetDpiForMonitor(h, MDT_EFFECTIVE_DPI, &d.dpi, &dy);
        result.push_back(d);
    }
    return result;
}
std::string display_json(const Display& d) {
    std::ostringstream o;
    o << "{\"display_id\":" << json(d.gdi) << ",\"monitor_device_path\":" << json(d.monitor)
      << ",\"adapter_device_path\":" << json(d.adapter)
      << ",\"adapter_luid\":{\"low\":" << d.path.targetInfo.adapterId.LowPart
      << ",\"high\":" << d.path.targetInfo.adapterId.HighPart << "},\"target_id\":" << d.path.targetInfo.id
      << ",\"source_id\":" << d.path.sourceInfo.id << ",\"x\":" << d.mode.position.x << ",\"y\":" << d.mode.position.y
      << ",\"width\":" << d.mode.width << ",\"height\":" << d.mode.height
      << ",\"rotation_degrees\":" << (unsigned(d.path.targetInfo.rotation) - 1) * 90
      << ",\"scale_milli\":" << d.dpi * 1000 / 96
      << ",\"refresh_numerator\":" << d.path.targetInfo.refreshRate.Numerator
      << ",\"refresh_denominator\":" << d.path.targetInfo.refreshRate.Denominator << '}'; return o.str();
}
std::string list_json() {
    std::string out = "["; bool first = true;
    for (const auto& d : displays(query())) { if (!first) out += ','; first = false; out += display_json(d); }
    return out + ']';
}
std::string modes_json(const std::wstring& name) {
    std::set<std::tuple<DWORD,DWORD,DWORD>> seen; std::string out = "[";
    for (DWORD i = 0;; ++i) {
        DEVMODEW m{}; m.dmSize = sizeof(m);
        if (!EnumDisplaySettingsExW(name.c_str(), i, &m, 0)) break;
        if (m.dmBitsPerPel != 32 || (m.dmDisplayFlags & DM_INTERLACED)) continue;
        if (!seen.emplace(m.dmPelsWidth, m.dmPelsHeight, m.dmDisplayFrequency).second) continue;
        if (out.size() > 1) out += ',';
        out += "{\"width\":" + std::to_string(m.dmPelsWidth) + ",\"height\":" + std::to_string(m.dmPelsHeight) + ",\"hz\":" + std::to_string(m.dmDisplayFrequency) + '}';
    }
    return out + ']';
}
bool same_existing(const Snapshot& a, const Snapshot& b, const std::wstring& excluded) {
    auto left = displays(a), right = displays(b);
    auto remove = [&](std::vector<Display>& v) { v.erase(std::remove_if(v.begin(), v.end(), [&](auto& d) { return d.monitor == excluded; }), v.end()); };
    remove(left); remove(right); if (left.size() != right.size()) return false;
    for (auto& x : left) {
        auto i = std::find_if(right.begin(), right.end(), [&](auto& y) { return x.monitor == y.monitor; });
        if (i == right.end()) return false;
        auto& y = *i;
        if (x.mode.width != y.mode.width || x.mode.height != y.mode.height || x.mode.pixelFormat != y.mode.pixelFormat ||
            x.mode.position.x != y.mode.position.x || x.mode.position.y != y.mode.position.y ||
            x.path.targetInfo.rotation != y.path.targetInfo.rotation || x.path.targetInfo.scaling != y.path.targetInfo.scaling ||
            uint64_t(x.path.targetInfo.refreshRate.Numerator) * y.path.targetInfo.refreshRate.Denominator !=
            uint64_t(y.path.targetInfo.refreshRate.Numerator) * x.path.targetInfo.refreshRate.Denominator) return false;
    }
    return true;
}
void apply(const Snapshot& s) {
    auto paths = s.paths; auto modes = s.modes;
    // 保留既有屏幕的完整模式；不允许系统偷偷调整物理显示器，不写持久显示数据库。
    const UINT flags = SDC_USE_SUPPLIED_DISPLAY_CONFIG;
    check(SetDisplayConfig(static_cast<UINT>(paths.size()), paths.data(), static_cast<UINT>(modes.size()), modes.data(), flags | SDC_VALIDATE), "validate_topology");
    check(SetDisplayConfig(static_cast<UINT>(paths.size()), paths.data(), static_cast<UINT>(modes.size()), modes.data(), flags | SDC_APPLY), "apply_topology");
}
Display extend(const Snapshot& original, DISPLAYCONFIG_PATH_INFO p, UINT width, UINT height, UINT hz, bool super_screen) {
    require(width >= 640 && width <= 7680 && height >= 480 && height <= 4320 && hz >= 24 && hz <= 240, "mode_range");
    auto name = gdi_name(p); bool supported = false;
    for (DWORD i = 0;; ++i) {
        DEVMODEW m{}; m.dmSize = sizeof(m);
        if (!EnumDisplaySettingsExW(name.c_str(), i, &m, 0)) break;
        if (m.dmPelsWidth == width && m.dmPelsHeight == height && m.dmDisplayFrequency == hz && m.dmBitsPerPel == 32 && !(m.dmDisplayFlags & DM_INTERLACED)) supported = true;
    }
    require(supported, "mode_not_supported");
    LONG right = 0;
    if (!super_screen) {
        for (auto& d : displays(original)) {
            require(!same_luid(d.path.sourceInfo.adapterId, p.sourceInfo.adapterId) || d.path.sourceInfo.id != p.sourceInfo.id, "clone_source_rejected");
            right = std::max(right, d.mode.position.x + static_cast<LONG>(d.mode.width));
        }
    }
    // 独占拓扑只提交新输出，原路径和模式完整保存在恢复日志中。
    Snapshot next = super_screen ? Snapshot{} : original;
    DISPLAYCONFIG_MODE_INFO m{};
    m.infoType = DISPLAYCONFIG_MODE_INFO_TYPE_SOURCE; m.id = p.sourceInfo.id; m.adapterId = p.sourceInfo.adapterId;
    m.sourceMode = {width, height, DISPLAYCONFIG_PIXELFORMAT_32BPP, {right, 0}};
    p.flags = DISPLAYCONFIG_PATH_ACTIVE;
    p.sourceInfo.modeInfoIdx = static_cast<UINT>(next.modes.size()); next.modes.push_back(m);
    p.targetInfo.modeInfoIdx = DISPLAYCONFIG_PATH_MODE_IDX_INVALID;
    p.targetInfo.rotation = DISPLAYCONFIG_ROTATION_IDENTITY; p.targetInfo.scaling = DISPLAYCONFIG_SCALING_IDENTITY;
    p.targetInfo.refreshRate = {hz, 1}; p.targetInfo.scanLineOrdering = DISPLAYCONFIG_SCANLINE_ORDERING_PROGRESSIVE;
    next.paths.push_back(p); apply(next);
    auto after = query(); auto target = monitor_name(p);
    if (super_screen) {
        require(after.paths.size() == 1, "super_screen_topology");
    } else {
        require(same_existing(original, after, target), "existing_display_changed");
    }
    for (const auto& d : displays(after)) if (d.monitor == target) {
        require(d.mode.width == width && d.mode.height == height && d.mode.position.x == right && d.mode.position.y == 0 &&
            d.path.targetInfo.refreshRate.Denominator &&
            uint64_t(d.path.targetInfo.refreshRate.Numerator) == uint64_t(hz) * d.path.targetInfo.refreshRate.Denominator,
            "requested_mode_not_applied");
        return d;
    }
    throw Error("new_display_not_active", ERROR_NOT_FOUND);
}
}
