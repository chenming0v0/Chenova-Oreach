// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "device.h"
#include "journal.h"
namespace vd {
class Session {
    std::filesystem::path state;
    Handle lock;
    Journal journal;
    Device device;
    Display current;
    Snapshot active_topology;
    bool super_screen = false;
    bool started = false;
    bool ready = false;
    bool matches_active_topology(const Snapshot& topology) const;
public:
    explicit Session(const std::filesystem::path& directory);
    ~Session();
    Display start(UINT width, UINT height, UINT hz, bool exclusive = false);
    Display resize(UINT width, UINT height, UINT hz);
    std::string status() const;
    std::wstring output() const { return current.gdi; }
    void stop();
    static void recover(const std::filesystem::path& directory);
};
}
