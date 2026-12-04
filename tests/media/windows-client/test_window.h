// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <windows.h>
#include <future>
#include <thread>
class TestWindow {
    std::thread thread_;
    HWND hwnd_ = nullptr;
public:
    TestWindow();
    ~TestWindow();
    HWND get() const { return hwnd_; }
    void resize(int width,int height);
};
