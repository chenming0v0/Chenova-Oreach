// SPDX-License-Identifier: GPL-3.0-only
#include "test_window.h"
#include <stdexcept>
TestWindow::TestWindow() {
    std::promise<HWND> ready;auto future=ready.get_future();
    thread_=std::thread([ready=std::move(ready)]() mutable {
        WNDCLASSW wc{};wc.lpfnWndProc=[](HWND h,UINT m,WPARAM w,LPARAM l)->LRESULT {
            if(m==WM_DESTROY) { PostQuitMessage(0);return 0; }
            return DefWindowProcW(h,m,w,l);
        };
        wc.hInstance=GetModuleHandleW(nullptr);wc.lpszClassName=L"OreachMediaSmoke";
        RegisterClassW(&wc);
        HWND window=CreateWindowW(wc.lpszClassName,L"Oreach cloud renderer smoke",WS_OVERLAPPEDWINDOW|WS_VISIBLE,
            100,100,960,600,nullptr,nullptr,wc.hInstance,nullptr);
        ready.set_value(window);
        if(window) { MSG msg;while(GetMessageW(&msg,nullptr,0,0)>0) { TranslateMessage(&msg);DispatchMessageW(&msg); } }
    });
    hwnd_=future.get();
    if(!hwnd_) {thread_.join();throw std::runtime_error("Interactive test window unavailable");}
}
TestWindow::~TestWindow() { if(hwnd_) PostMessageW(hwnd_,WM_CLOSE,0,0);if(thread_.joinable())thread_.join(); }
void TestWindow::resize(int width,int height) { SetWindowPos(hwnd_,nullptr,0,0,width,height,SWP_NOMOVE|SWP_NOZORDER); }
