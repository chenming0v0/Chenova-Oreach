// SPDX-License-Identifier: GPL-3.0-only
#include "overlay.h"
#include <cstdio>

namespace oreach::windows::gap {
namespace { constexpr wchar_t className[] = L"OreachFrameGapOverlay"; }
LRESULT CALLBACK Overlay::windowProc(HWND window, UINT message, WPARAM w, LPARAM l) {
    if (message == WM_NCCREATE) {
        auto* info = reinterpret_cast<CREATESTRUCTW*>(l);
        SetWindowLongPtrW(window, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(info->lpCreateParams));
    }
    auto* self = reinterpret_cast<Overlay*>(GetWindowLongPtrW(window, GWLP_USERDATA));
    if (message == WM_NCHITTEST) return HTTRANSPARENT;
    if (message == WM_MOUSEACTIVATE) return MA_NOACTIVATE;
    if (message == WM_ERASEBKGND) return 1;
    if (message == WM_PAINT && self) {
        PAINTSTRUCT ps{};
        HDC dc = BeginPaint(window, &ps);
        if (const auto& layer = self->layer_) {
            BITMAPINFO bitmap{};
            bitmap.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
            bitmap.bmiHeader.biWidth = layer->width; bitmap.bmiHeader.biHeight = -layer->height;
            bitmap.bmiHeader.biPlanes = 1; bitmap.bmiHeader.biBitCount = 32;
            bitmap.bmiHeader.biCompression = BI_RGB;
            RECT client{}; GetClientRect(window, &client);
            SetStretchBltMode(dc, COLORONCOLOR);
            StretchDIBits(dc, 0, 0, client.right, client.bottom, 0, 0, layer->width, layer->height,
                          layer->pixels.data(), &bitmap, DIB_RGB_COLORS, SRCCOPY);
        }
        EndPaint(window, &ps);
        return 0;
    }
    return DefWindowProcW(window, message, w, l);
}
bool Overlay::create() {
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            className, &module_)) return false;
    WNDCLASSW wc{};
    wc.hInstance = module_; wc.lpfnWndProc = windowProc; wc.lpszClassName = className;
    registered_ = RegisterClassW(&wc) != 0;
    if (!registered_ && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) return false;
    window_ = CreateWindowExW(WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_NOACTIVATE | WS_EX_NOPARENTNOTIFY,
                              className, L"", WS_CHILD | WS_DISABLED, 0, 0, 0, 0, parent_, nullptr, module_, this);
    return window_ && SetLayeredWindowAttributes(window_, RGB(1, 0, 1), 0, LWA_COLORKEY);
}
Overlay::~Overlay() {
    if (window_) DestroyWindow(window_);
    if (registered_) UnregisterClassW(className, module_);
}
void Overlay::hide() {
    if (layer_) {
        layer_.reset();
        ShowWindow(window_, SW_HIDE);
    }
}
void Overlay::show(std::shared_ptr<const Layer> layer, const RECT& bounds) {
    if (unavailable_ || !IsWindowVisible(parent_) || IsIconic(GetAncestor(parent_, GA_ROOT)) || IsRectEmpty(&bounds)) {
        hide(); return;
    }
    if (!window_ && !create()) {
        std::fprintf(stderr, "oreach framegen overlay unavailable (%lu)\n", GetLastError());
        unavailable_ = true; return;
    }
    if (layer == layer_ && EqualRect(&bounds_, &bounds)) return;
    bool reposition = !layer_ || !EqualRect(&bounds_, &bounds);
    bounds_ = bounds; layer_ = std::move(layer);
    if (reposition) SetWindowPos(window_, HWND_TOP, bounds.left, bounds.top, bounds.right - bounds.left,
                                 bounds.bottom - bounds.top, SWP_NOACTIVATE | SWP_SHOWWINDOW);
    InvalidateRect(window_, nullptr, FALSE);
    UpdateWindow(window_);
}
}
