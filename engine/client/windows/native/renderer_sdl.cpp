// SPDX-License-Identifier: GPL-3.0-only
// 像素格式选择、YUV 上传与宽高比处理改编自 Moonlight Qt sdlvid.cpp；见 SOURCES.md。
#include "renderer_sdl.h"
#include <algorithm>
#include <filesystem>
#include <fstream>
namespace oreach::windows {
Renderer::~Renderer() {
    d3d_.reset();
    if (texture_) SDL_DestroyTexture(texture_);
    if (renderer_) SDL_DestroyRenderer(renderer_);
    // SDL_WINDOW_FOREIGN 包装的 HWND 仍由 AWT/壳持有。
    if (window_) SDL_DestroyWindow(window_);
    sws_freeContext(scaler_);
    if (initialized_) SDL_QuitSubSystem(SDL_INIT_VIDEO | SDL_INIT_EVENTS);
}
void Renderer::open(HWND hwnd, bool d3d11) {
    hwnd_ = hwnd;
    SDL_SetMainReady();
    require(SDL_InitSubSystem(SDL_INIT_VIDEO | SDL_INIT_EVENTS) == 0, -12, 11, "SDL video initialization failed");
    initialized_ = true;
    SDL_SetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE, "1");
    window_ = SDL_CreateWindowFrom(hwnd);
    require(window_ != nullptr, -12, 11, "SDL HWND wrapping failed");
    if (d3d11) {
        try { d3d_ = std::make_unique<D3dRenderer>(hwnd); } catch (const Failure&) { d3d_.reset(); }
        if (d3d_) return;
    }
    if (!renderer_) renderer_ = SDL_CreateRenderer(window_, -1, SDL_RENDERER_SOFTWARE);
    require(renderer_ != nullptr, -12, 11, "SDL output renderer unavailable");
    SDL_SetRenderDrawColor(renderer_, 0, 0, 0, 255);
}
std::string Renderer::name() const {
    if (d3d_) return "direct3d11";
    SDL_RendererInfo info{};
    return SDL_GetRendererInfo(renderer_, &info) == 0 ? info.name : "unavailable";
}
void Renderer::invalidate() { if (texture_) SDL_DestroyTexture(texture_); texture_ = nullptr; }
static void save_bmp(SDL_Renderer* renderer, int w, int h, const std::wstring& path) {
    SDL_Surface* raw = SDL_CreateRGBSurfaceWithFormat(0, w, h, 32, SDL_PIXELFORMAT_ARGB8888);
    auto surface = std::unique_ptr<SDL_Surface, decltype(&SDL_FreeSurface)>(raw, SDL_FreeSurface);
    require(raw != nullptr, -26, 11, "Readback allocation failed");
    require(SDL_RenderReadPixels(renderer, nullptr, SDL_PIXELFORMAT_ARGB8888, raw->pixels, raw->pitch) == 0, -26, 11, "Render target readback failed");
    save_surface_bmp(raw, path);
}
void save_surface_bmp(SDL_Surface* surface, const std::wstring& path) {
    FILE* file = nullptr;
    require(_wfopen_s(&file, path.c_str(), L"wb") == 0 && file, -26, 11, "Readback file open failed");
    SDL_RWops* rw = SDL_RWFromFP(file, SDL_TRUE);
    if (!rw) { fclose(file); throw Failure(-26, 11, "Readback stream failed"); }
    require(SDL_SaveBMP_RW(surface, rw, 1) == 0, -26, 11, "Readback write failed");
}
bool Renderer::present(const Decoded& d, const std::wstring& screenshot) {
    if (d3d_) {
        try { return d3d_->present(d, rectangle_, screenshot); }
        catch (const Failure& failure) {
            if (failure.code == OREACH_MEDIA_IO || failure.code == OREACH_MEDIA_STALE_HANDLE) throw;
            d3d_.reset();
            renderer_ = SDL_CreateRenderer(window_, -1, SDL_RENDERER_SOFTWARE);
            require(renderer_ != nullptr, -12, 11, "D3D11 fallback renderer unavailable");
            SDL_SetRenderDrawColor(renderer_, 0, 0, 0, 255);
        }
    }
    require(IsWindow(hwnd_) != FALSE, -7, 11, "Presentation HWND lost");
    if (!IsWindowVisible(hwnd_) || IsIconic(GetAncestor(hwnd_, GA_ROOT))) return false;
    int w = 0, h = 0;
    require(SDL_GetRendererOutputSize(renderer_, &w, &h) == 0, -25, 11, "Output geometry unavailable");
    if (w <= 0 || h <= 0) return false;
    AVFrame* f = d.frame.get();
    bool planar = f->format == AV_PIX_FMT_YUV420P || f->format == AV_PIX_FMT_YUVJ420P;
    bool nv12 = f->format == AV_PIX_FMT_NV12;
    bool full = f->color_range == AVCOL_RANGE_JPEG || f->format == AV_PIX_FMT_YUVJ420P;
    // SDL2 只原生支持 BT601 全范围；其余组合经 swscale 明确转换。
    bool rgb = (!planar && !nv12) || d.tag.colorspace == 2 || (full && d.tag.colorspace != 0);
    Uint32 pixel = rgb ? SDL_PIXELFORMAT_ARGB8888 : nv12 ? SDL_PIXELFORMAT_NV12 : SDL_PIXELFORMAT_IYUV;
    if (width_ != f->width || height_ != f->height || pixel_ != pixel) invalidate();
    if (!texture_) {
        texture_ = SDL_CreateTexture(renderer_, pixel, SDL_TEXTUREACCESS_STREAMING, f->width, f->height);
        require(texture_ != nullptr, -25, 11, "SDL video texture unavailable");
        SDL_SetTextureBlendMode(texture_, SDL_BLENDMODE_NONE);
        width_ = f->width; height_ = f->height; pixel_ = pixel;
    }
    int rc = 0;
    if (rgb) {
        scaler_ = sws_getCachedContext(scaler_, f->width, f->height, AVPixelFormat(f->format), f->width, f->height,
                                       AV_PIX_FMT_BGRA, SWS_BILINEAR, nullptr, nullptr, nullptr);
        require(scaler_ != nullptr, -25, 11, "Pixel conversion unavailable");
        int cs = d.tag.colorspace == 2 ? SWS_CS_BT2020 : d.tag.colorspace == 1 ? SWS_CS_ITU709 : SWS_CS_ITU601;
        require(sws_setColorspaceDetails(scaler_, sws_getCoefficients(cs), full, sws_getCoefficients(cs), 1, 0, 1 << 16, 1 << 16) >= 0, -25, 11, "Colorspace conversion failed");
        void* pixels = nullptr; int pitch = 0;
        require(SDL_LockTexture(texture_, nullptr, &pixels, &pitch) == 0, -25, 11, "Texture lock failed");
        uint8_t* output[4]{static_cast<uint8_t*>(pixels)}; int strides[4]{pitch};
        rc = sws_scale(scaler_, f->data, f->linesize, 0, f->height, output, strides);
        SDL_UnlockTexture(texture_);
        require(rc == f->height, -25, 11, "Pixel conversion failed"); rc = 0;
    } else {
        SDL_SetYUVConversionMode(full ? SDL_YUV_CONVERSION_JPEG : d.tag.colorspace == 1 ? SDL_YUV_CONVERSION_BT709 : SDL_YUV_CONVERSION_BT601);
        if (nv12) rc = SDL_UpdateNVTexture(texture_, nullptr, f->data[0], f->linesize[0], f->data[1], f->linesize[1]);
        else rc = SDL_UpdateYUVTexture(texture_, nullptr, f->data[0], f->linesize[0], f->data[1], f->linesize[1], f->data[2], f->linesize[2]);
    }
    require(rc == 0, -25, 11, "Video texture upload failed");
    double ratio = std::min(double(w) / f->width, double(h) / f->height);
    rectangle_ = {0, 0, std::max(1, int(f->width * ratio)), std::max(1, int(f->height * ratio))};
    rectangle_.x = (w - rectangle_.w) / 2; rectangle_.y = (h - rectangle_.h) / 2;
    require(SDL_RenderClear(renderer_) == 0 && SDL_RenderCopy(renderer_, texture_, nullptr, &rectangle_) == 0, -25, 11, "Video draw failed");
    // SDL2 的 backbuffer 在 present 后失效，因此在同一目标提交前读回。
    if (!screenshot.empty()) save_bmp(renderer_, w, h, screenshot);
    SDL_ClearError();
    SDL_RenderPresent(renderer_);
    require(*SDL_GetError() == '\0', -25, 11, "SDL present failed");
    return true;
}
}
