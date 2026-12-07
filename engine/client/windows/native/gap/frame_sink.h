// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <cstdint>
struct AVFrame;
namespace oreach::windows::gap {
class FrameSink {
public:
    virtual ~FrameSink() = default;
    virtual void incoming() noexcept = 0;
    virtual void presented(AVFrame* frame, uint64_t index, uint64_t pts, uint64_t shown) noexcept = 0;
};
}
