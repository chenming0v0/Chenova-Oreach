// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "common.h"
namespace vd {
struct Journal {
    Snapshot before;
    std::vector<std::wstring> targets;
    std::wstring token, owned_monitor;
    void save(const std::filesystem::path& path, bool replace = false) const;
    static Journal load(const std::filesystem::path& path);
    void restore(const std::filesystem::path& path, bool verified_owner = false) const;
};
void private_directory(const std::filesystem::path& path);
}
