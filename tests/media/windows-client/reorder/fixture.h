// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "common.h"
#include <filesystem>
#include <vector>

namespace reorder {
constexpr unsigned FrameCount = 48, Fps = 12, Width = 640, Height = 360;
constexpr uint64_t IndexBase = 0x100000000ULL + 100, PtsBase = 0x200000000ULL;
struct AccessUnit {
    uint64_t offset = 0, size = 0, index = 0, pts = 0;
    unsigned display = 0;
    bool key = false;
    char picture = '?';
};
struct Fixture {
    bool reordered = true;
    std::vector<uint8_t> bytes;
    std::vector<AccessUnit> units;
    std::vector<size_t> presentation;
    oreach_media_video_frame_v1 frame(size_t n, const oreach_media_context_v1& context) const;
};
void ensure(bool condition, const char* message);
void cloud_process(const std::filesystem::path& exe, const std::vector<std::wstring>& args,
                   const std::filesystem::path& cwd, const std::filesystem::path& out,
                   const std::filesystem::path& err);
Fixture make_fixture(const std::filesystem::path& tools, const std::filesystem::path& output, bool reordered = true);
void run_sink(const Fixture& fixture, const std::filesystem::path& output, bool hidden);
void run_bridge(const Fixture& fixture, const std::filesystem::path& output);
}
