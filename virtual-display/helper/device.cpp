// SPDX-License-Identifier: AGPL-3.0-only
#include "device.h"
#include <setupapi.h>
#include <cfgmgr32.h>
#include <initguid.h>
#include <devpkey.h>
namespace vd {
std::wstring interface_instance(const std::wstring& path) {
    ULONG bytes = 0; DEVPROPTYPE type = 0;
    CONFIGRET rc = CM_Get_Device_Interface_PropertyW(path.c_str(), &DEVPKEY_Device_InstanceId, &type, nullptr, &bytes, 0);
    require(rc == CR_BUFFER_SMALL && bytes > 0, "interface_instance_size");
    std::vector<wchar_t> text(bytes / sizeof(wchar_t) + 1);
    rc = CM_Get_Device_Interface_PropertyW(path.c_str(), &DEVPKEY_Device_InstanceId, &type, reinterpret_cast<BYTE*>(text.data()), &bytes, 0);
    require(rc == CR_SUCCESS && type == DEVPROP_TYPE_STRING, "interface_instance");
    return text.data();
}
static bool ancestor_matches(const std::wstring& path, const std::wstring& instance) {
    auto id = interface_instance(path);
    DEVINST dev = 0;
    if (CM_Locate_DevNodeW(&dev, id.data(), CM_LOCATE_DEVNODE_NORMAL) != CR_SUCCESS) return false;
    for (int depth = 0; depth < 32; ++depth) {
        wchar_t text[MAX_DEVICE_ID_LEN]{};
        if (CM_Get_Device_IDW(dev, text, MAX_DEVICE_ID_LEN, 0) != CR_SUCCESS) return false;
        if (_wcsicmp(text, instance.c_str()) == 0) return true;
        DEVINST parent = 0;
        if (CM_Get_Parent(&parent, dev, 0) != CR_SUCCESS) return false;
        dev = parent;
    }
    return false;
}
bool belongs_to(const DISPLAYCONFIG_PATH_INFO& p, const std::wstring& instance) {
    // IDD 可指定独立的渲染 GPU；优先沿 monitor 的 PnP 父链查找自有软件设备。
    return ancestor_matches(monitor_name(p), instance) || ancestor_matches(adapter_name(p), instance);
}
void reject_existing_driver() {
    HDEVINFO set = SetupDiGetClassDevsW(nullptr, nullptr, nullptr, DIGCF_ALLCLASSES | DIGCF_PRESENT);
    if (set == INVALID_HANDLE_VALUE) throw Error("enumerate_pnp", GetLastError());
    struct Guard { HDEVINFO h; ~Guard() { SetupDiDestroyDeviceInfoList(h); } } guard{set};
    SP_DEVINFO_DATA d{}; d.cbSize = sizeof(d);
    for (DWORD i = 0; SetupDiEnumDeviceInfo(set, i, &d); ++i) {
        wchar_t hw[4096]{}; DWORD type = 0;
        if (!SetupDiGetDeviceRegistryPropertyW(set, &d, SPDRP_HARDWAREID, &type, reinterpret_cast<BYTE*>(hw), sizeof(hw), nullptr)) continue;
        for (const wchar_t* p = hw; *p; p += wcslen(p) + 1)
            require(_wcsicmp(p, L"MttVDD") != 0 && _wcsicmp(p, L"Root\\MttVDD") != 0, "existing_mttvdd_instance_conflict");
    }
}
static VOID CALLBACK created(HSWDEVICE, HRESULT result, PVOID context, PCWSTR instance) {
    auto* c = static_cast<Device::Completion*>(context);
    c->result = result; if (instance) c->instance = instance; SetEvent(c->ready.value); c->release();
}
Device::Device() : completion(new Completion) { require(completion->ready.value != nullptr, "device_event"); }
Device::~Device() { close(); completion->release(); }
void Device::close() {
    if (handle) { SwDeviceClose(handle); handle = nullptr; }
}
void Device::create(const std::wstring& token) {
    SW_DEVICE_CREATE_INFO info{}; info.cbSize = sizeof(info);
    info.pszInstanceId = token.c_str(); info.pszzHardwareIds = L"MttVDD\0";
    info.pszzCompatibleIds = L"MttVDD\0";
    info.pszDeviceDescription = L"Oreach temporary virtual display (VirtualDrivers MttVDD)";
    info.CapabilityFlags = SWDeviceCapabilitiesRemovable | SWDeviceCapabilitiesSilentInstall | SWDeviceCapabilitiesDriverRequired;
    completion->references.fetch_add(1);
    HRESULT hr = SwDeviceCreate(L"OreachVdd77", L"HTREE\\ROOT\\0", &info, 0, nullptr, created, completion, &handle);
    if (FAILED(hr)) { completion->release(); throw Error("software_device_create", static_cast<DWORD>(hr)); }
    DWORD wait = WaitForSingleObject(completion->ready.value, 30000);
    if (wait != WAIT_OBJECT_0) {
        // 回调持有独立引用，超时关闭后迟到的回调仍可安全结束。
        close(); throw Error("software_device_callback_timeout", ERROR_TIMEOUT);
    }
    if (FAILED(completion->result)) throw Error("software_device_enumeration", static_cast<DWORD>(completion->result));
    check(static_cast<LONG>(SwDeviceSetLifetime(handle, SWDeviceLifetimeHandle)), "software_device_lifetime");
}
std::wstring Device::instance() const { return completion->instance; }
DISPLAYCONFIG_PATH_INFO Device::wait_target() {
    for (int retry = 0; retry < 100; ++retry) {
        std::vector<DISPLAYCONFIG_PATH_INFO> candidates;
        for (auto& p : query(QDC_ALL_PATHS).paths) {
            if (!p.targetInfo.targetAvailable || !belongs_to(p, instance())) continue;
            bool duplicate = false;
            for (auto& q : candidates) if (same_luid(q.targetInfo.adapterId, p.targetInfo.adapterId) && q.targetInfo.id == p.targetInfo.id) duplicate = true;
            if (!duplicate) candidates.push_back(p);
        }
        require(candidates.size() <= 1, "upstream_monitor_count_must_be_one");
        if (candidates.size() == 1) { verify_binding(instance()); return candidates.front(); }
        Sleep(200);
    }
    throw Error("driver_no_monitor", ERROR_TIMEOUT);
}
}
