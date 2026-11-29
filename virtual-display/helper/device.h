// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "common.h"
#include <swdevice.h>
#include <atomic>
namespace vd {
std::wstring interface_instance(const std::wstring& path);
bool belongs_to(const DISPLAYCONFIG_PATH_INFO& p, const std::wstring& instance);
void reject_existing_driver();
void verify_binding(const std::wstring& instance);
struct Device {
    struct Completion {
        std::atomic<UINT> references{1};
        Handle ready{CreateEventW(nullptr, TRUE, FALSE, nullptr)};
        HRESULT result = E_PENDING;
        std::wstring instance;
        void release() { if (references.fetch_sub(1) == 1) delete this; }
    };
    Completion* completion;
    HSWDEVICE handle = nullptr;
    Device();
    ~Device();
    void create(const std::wstring& token);
    void close();
    std::wstring instance() const;
    DISPLAYCONFIG_PATH_INFO wait_target();
};
}
