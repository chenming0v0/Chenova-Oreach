// SPDX-License-Identifier: AGPL-3.0-only
#include "../helper/common.h"
#include <d3d11.h>
#include <dxgi1_2.h>
#include <wrl/client.h>
#include <fstream>
#include <iostream>
using Microsoft::WRL::ComPtr;
namespace {
constexpr int W = 256, H = 128;
struct Pattern { DWORD seed; };
COLORREF color(DWORD seed, int tile) {
    DWORD v = seed ^ (0x9e3779b9u * (tile + 1));
    return RGB(32 + ((v >> 16) & 191), 32 + ((v >> 8) & 191), 32 + (v & 191));
}
LRESULT CALLBACK procedure(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
    if (msg == WM_PAINT) {
        PAINTSTRUCT ps{}; HDC dc = BeginPaint(hwnd, &ps);
        auto* pattern = reinterpret_cast<Pattern*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
        if (pattern) for (int i = 0; i < 8; ++i) {
            RECT r{i * 32, 0, (i + 1) * 32, H}; HBRUSH brush = CreateSolidBrush(color(pattern->seed, i));
            FillRect(dc, &r, brush); DeleteObject(brush);
        }
        EndPaint(hwnd, &ps); return 0;
    }
    return DefWindowProcW(hwnd, msg, w, l);
}
void pump() { MSG m{}; while (PeekMessageW(&m, nullptr, 0, 0, PM_REMOVE)) { TranslateMessage(&m); DispatchMessageW(&m); } }
void save_bmp(const std::filesystem::path& path, const std::vector<BYTE>& pixels) {
    BITMAPFILEHEADER fh{}; BITMAPINFOHEADER ih{};
    fh.bfType = 0x4d42; fh.bfOffBits = sizeof(fh) + sizeof(ih); fh.bfSize = fh.bfOffBits + W * H * 4;
    ih.biSize = sizeof(ih); ih.biWidth = W; ih.biHeight = -H; ih.biPlanes = 1; ih.biBitCount = 32; ih.biCompression = BI_RGB;
    std::ofstream file(path, std::ios::binary); file.write(reinterpret_cast<char*>(&fh), sizeof(fh));
    file.write(reinterpret_cast<char*>(&ih), sizeof(ih)); file.write(reinterpret_cast<const char*>(pixels.data()), pixels.size());
    vd::require(bool(file), "pixel_evidence_write");
}
std::vector<BYTE> capture(const vd::Display& display) {
    ComPtr<IDXGIFactory1> factory; vd::require(SUCCEEDED(CreateDXGIFactory1(IID_PPV_ARGS(&factory))), "dxgi_factory");
    for (UINT ai = 0;; ++ai) {
        ComPtr<IDXGIAdapter1> adapter; if (factory->EnumAdapters1(ai, &adapter) == DXGI_ERROR_NOT_FOUND) break;
        for (UINT oi = 0;; ++oi) {
            ComPtr<IDXGIOutput> output; if (adapter->EnumOutputs(oi, &output) == DXGI_ERROR_NOT_FOUND) break;
            DXGI_OUTPUT_DESC desc{}; vd::require(SUCCEEDED(output->GetDesc(&desc)), "dxgi_output");
            if (display.gdi != desc.DeviceName) continue;
            ComPtr<ID3D11Device> device; ComPtr<ID3D11DeviceContext> context;
            HRESULT hr = D3D11CreateDevice(adapter.Get(), D3D_DRIVER_TYPE_UNKNOWN, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                nullptr, 0, D3D11_SDK_VERSION, &device, nullptr, &context);
            vd::require(SUCCEEDED(hr), "d3d_device");
            ComPtr<IDXGIOutput1> out1; vd::require(SUCCEEDED(output.As(&out1)), "dxgi_output1");
            ComPtr<IDXGIOutputDuplication> dup; hr = out1->DuplicateOutput(device.Get(), &dup);
            if (FAILED(hr)) throw vd::Error("ddx_capture_unavailable", static_cast<DWORD>(hr));
            for (int attempt = 0; attempt < 30; ++attempt) {
                pump(); DXGI_OUTDUPL_FRAME_INFO info{}; ComPtr<IDXGIResource> resource;
                hr = dup->AcquireNextFrame(100, &info, &resource);
                if (hr == DXGI_ERROR_WAIT_TIMEOUT) continue;
                if (FAILED(hr)) throw vd::Error("ddx_acquire", static_cast<DWORD>(hr));
                struct Frame { IDXGIOutputDuplication* d; ~Frame() { d->ReleaseFrame(); } } frame{dup.Get()};
                ComPtr<ID3D11Texture2D> source; vd::require(SUCCEEDED(resource.As(&source)), "ddx_texture");
                D3D11_TEXTURE2D_DESC td{}; source->GetDesc(&td);
                vd::require(td.Format == DXGI_FORMAT_B8G8R8A8_UNORM && td.Width >= W + 64 && td.Height >= H + 64, "ddx_sdr_format");
                td.Width = W; td.Height = H; td.Usage = D3D11_USAGE_STAGING; td.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
                td.BindFlags = 0; td.MiscFlags = 0;
                ComPtr<ID3D11Texture2D> staging; vd::require(SUCCEEDED(device->CreateTexture2D(&td, nullptr, &staging)), "ddx_staging");
                D3D11_BOX box{64, 64, 0, 64 + W, 64 + H, 1};
                context->CopySubresourceRegion(staging.Get(), 0, 0, 0, 0, source.Get(), 0, &box);
                D3D11_MAPPED_SUBRESOURCE mapped{};
                vd::require(SUCCEEDED(context->Map(staging.Get(), 0, D3D11_MAP_READ, 0, &mapped)), "ddx_map");
                std::vector<BYTE> pixels(W * H * 4);
                for (int y = 0; y < H; ++y) memcpy(pixels.data() + y * W * 4, static_cast<BYTE*>(mapped.pData) + y * mapped.RowPitch, W * 4);
                context->Unmap(staging.Get(), 0); return pixels;
            }
            throw vd::Error("ddx_no_frame", ERROR_TIMEOUT);
        }
    }
    throw vd::Error("display_missing_from_dxgi", ERROR_NOT_FOUND);
}
void verify(const std::vector<BYTE>& p, DWORD seed) {
    for (int i = 0; i < 8; ++i) {
        auto c = color(seed, i); size_t offset = (H / 2 * W + i * 32 + 16) * 4;
        vd::require(abs(int(p[offset]) - GetBValue(c)) <= 8 && abs(int(p[offset+1]) - GetGValue(c)) <= 8 &&
            abs(int(p[offset+2]) - GetRValue(c)) <= 8, "desktop_nonce_pixel_mismatch");
    }
}
}
int wmain(int argc, wchar_t** argv) {
    std::vector<HWND> windows;
    try {
        vd::normal_desktop(); vd::require(argc == 3, "usage_pixels_gdi_output_directory");
        auto all = vd::displays(vd::query());
        auto target = std::find_if(all.begin(), all.end(), [&](auto& d) { return d.gdi == argv[1]; });
        auto physical = std::find_if(all.begin(), all.end(), [&](auto& d) { return d.gdi != argv[1]; });
        vd::require(target != all.end() && physical != all.end(), "two_displays_required");
        auto nonce = vd::guid(); DWORD seed = 2166136261u; for (auto c : nonce) seed = (seed ^ c) * 16777619u;
        Pattern patterns[2]{{seed}, {seed ^ 0xa5a5a5a5u}};
        vd::Display selected[2]{*target, *physical};
        WNDCLASSW wc{}; wc.lpfnWndProc = procedure; wc.hInstance = GetModuleHandleW(nullptr); wc.lpszClassName = L"OreachVddPixels77";
        vd::require(RegisterClassW(&wc) != 0, "pixel_window_class");
        for (int i = 0; i < 2; ++i) {
            auto& d = selected[i]; HWND h = CreateWindowExW(WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE, wc.lpszClassName,
                L"Oreach cloud display evidence", WS_POPUP, d.mode.position.x + 64, d.mode.position.y + 64, W, H, nullptr, nullptr, wc.hInstance, nullptr);
            vd::require(h != nullptr, "pixel_window"); windows.push_back(h);
            SetWindowLongPtrW(h, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(&patterns[i])); ShowWindow(h, SW_SHOWNOACTIVATE); UpdateWindow(h);
        }
        for (int i = 0; i < 10; ++i) { pump(); Sleep(50); }
        for (int i = 0; i < 2; ++i) {
            auto pixels = capture(selected[i]); save_bmp(std::filesystem::path(argv[2]) / (i == 0 ? L"virtual.bmp" : L"physical.bmp"), pixels);
            verify(pixels, patterns[i].seed);
        }
        std::cout << "{\"dxgi_desktop_pixels\":\"passed\",\"nonce\":" << vd::json(nonce)
            << ",\"virtual_display\":" << vd::json(target->gdi) << ",\"physical_display\":" << vd::json(physical->gdi) << "}" << std::endl;
        for (auto h : windows) DestroyWindow(h); return 0;
    } catch (const std::exception& e) {
        for (auto h : windows) DestroyWindow(h); std::cerr << e.what() << std::endl; return 1;
    }
}
