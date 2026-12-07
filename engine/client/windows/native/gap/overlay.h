// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "session.h"
#include <windows.h>

namespace oreach::windows::gap {
class Overlay {
    HWND parent_, window_ = nullptr;
    HINSTANCE module_ = nullptr;
    bool registered_ = false, unavailable_ = false;
    RECT bounds_{};
    std::shared_ptr<const Layer> layer_;
    bool create();
    static LRESULT CALLBACK windowProc(HWND window, UINT message, WPARAM w, LPARAM l);
public:
    explicit Overlay(HWND parent) : parent_(parent) {}
    ~Overlay();
    void hide();
    void show(std::shared_ptr<const Layer> layer, const RECT& bounds);
};
}
