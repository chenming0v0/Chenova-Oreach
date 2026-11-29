// SPDX-License-Identifier: AGPL-3.0-only
#include "device.h"
#include <cfgmgr32.h>
#include <devpkey.h>
#include <wincrypt.h>
#include <iomanip>
#include <sstream>
namespace vd {
static std::string sha256(const std::filesystem::path& path) {
    Handle file(CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr));
    if (file.value == INVALID_HANDLE_VALUE) throw Error("bound_driver_file", GetLastError());
    HCRYPTPROV provider = 0; HCRYPTHASH hash = 0;
    struct Crypto { HCRYPTPROV& p; HCRYPTHASH& h; ~Crypto() { if (h) CryptDestroyHash(h); if (p) CryptReleaseContext(p, 0); } } guard{provider, hash};
    if (!CryptAcquireContextW(&provider, nullptr, nullptr, PROV_RSA_AES, CRYPT_VERIFYCONTEXT) || !CryptCreateHash(provider, CALG_SHA_256, 0, 0, &hash))
        throw Error("driver_hash_init", GetLastError());
    BYTE bytes[65536]; DWORD read = 0;
    for (;;) {
        if (!ReadFile(file.value, bytes, sizeof(bytes), &read, nullptr)) throw Error("driver_hash_read", GetLastError());
        if (!read) break;
        if (!CryptHashData(hash, bytes, read, 0)) throw Error("driver_hash_update", GetLastError());
    }
    BYTE value[32]{}; DWORD size = sizeof(value);
    if (!CryptGetHashParam(hash, HP_HASHVAL, value, &size, 0)) throw Error("driver_hash_finish", GetLastError());
    std::ostringstream out;
    for (BYTE b : value) out << std::hex << std::setw(2) << std::setfill('0') << unsigned(b);
    return out.str();
}
void verify_binding(const std::wstring& instance) {
    auto id = instance; DEVINST device = 0;
    require(CM_Locate_DevNodeW(&device, id.data(), CM_LOCATE_DEVNODE_NORMAL) == CR_SUCCESS, "bound_device_missing");
    wchar_t name[512]{}; ULONG size = sizeof(name); DEVPROPTYPE type = 0;
    require(CM_Get_DevNode_PropertyW(device, &DEVPKEY_Device_DriverInfPath, &type, reinterpret_cast<BYTE*>(name), &size, 0) == CR_SUCCESS && type == DEVPROP_TYPE_STRING,
        "bound_inf_missing");
    std::filesystem::path inf(name); require(inf == inf.filename(), "bound_inf_name");
    wchar_t windows[MAX_PATH]{}, system[MAX_PATH]{};
    require(GetWindowsDirectoryW(windows, MAX_PATH) > 0 && GetSystemDirectoryW(system, MAX_PATH) > 0, "windows_paths");
    require(sha256(std::filesystem::path(windows) / L"INF" / inf) == "550d211fe481e74dfe3f9d724ed78be48b3a9113405965d683d9373e8d672f5d", "bound_inf_hash_mismatch");
    require(sha256(std::filesystem::path(system) / L"drivers/UMDF/MttVDD.dll") == "c9ca837f57a98fbd43bc416a7f535a95843626e7759eaf85cf0cd7ce334dbb05", "bound_driver_hash_mismatch");
}
}
