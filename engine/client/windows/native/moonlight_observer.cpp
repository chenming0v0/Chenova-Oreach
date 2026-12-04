// SPDX-License-Identifier: GPL-3.0-only
#include "moonlight_observer.h"
#include <wrl/client.h>
#include <cstdio>
#include <utility>
namespace oreach::windows {
using Microsoft::WRL::ComPtr;
static std::atomic<HWND> surface_window{nullptr};
static thread_local AVFrame* render_frame=nullptr;
void observerWindow(HWND window) { surface_window=window;render_frame=nullptr; }
AVFrame* observe_render_frame(AVFrame* frame) { render_frame=frame;SDL_ClearError();return frame; }
static bool visible() {
    HWND w=surface_window.load();
    return w && IsWindow(w) && IsWindowVisible(w) && !IsIconic(GetAncestor(w,GA_ROOT));
}
static void save(SDL_Surface* surface,const std::wstring& path) {
    FILE* file=nullptr;
    require(_wfopen_s(&file,path.c_str(),L"wb")==0 && file,-26,11,"Readback file open failed");
    SDL_RWops* rw=SDL_RWFromFP(file,SDL_TRUE);
    if(!rw){fclose(file);throw Failure(-26,11,"Readback stream failed");}
    require(SDL_SaveBMP_RW(surface,rw,1)==0,-26,11,"Readback write failed");
}
using Surface=std::unique_ptr<SDL_Surface,decltype(&SDL_FreeSurface)>;
static Surface pixels(int width,int height) {
    Surface surface(SDL_CreateRGBSurfaceWithFormat(0,width,height,32,SDL_PIXELFORMAT_ARGB8888),SDL_FreeSurface);
    require(bool(surface),-26,11,"Readback allocation failed");return surface;
}
void observed_sdl_present(SDL_Renderer* renderer) noexcept {
    auto bridge=MoonlightBridge::active();
    // prepareToRender 的清屏不是视频帧。
    AVFrame* frame=std::exchange(render_frame,nullptr);
    try {
        if(bridge && frame && visible()) {
            auto path=bridge->takeReadback();
            if(!path.empty()) {
                int w=0,h=0;require(SDL_GetRendererOutputSize(renderer,&w,&h)==0,-26,11,"Readback dimensions failed");
                auto surface=pixels(w,h);
                require(SDL_RenderReadPixels(renderer,nullptr,SDL_PIXELFORMAT_ARGB8888,surface->pixels,surface->pitch)==0,-26,11,"SDL target readback failed");
                save(surface.get(),path);
            }
        }
        bool draw_failed=frame && *SDL_GetError();
        if(draw_failed && bridge)bridge->failure(SDL_GetError());
        SDL_ClearError();SDL_RenderPresent(renderer);
        if(*SDL_GetError()) { if(bridge)bridge->failure(SDL_GetError());return; }
        if(bridge && frame && !draw_failed && visible())bridge->presented(frame);
    } catch(const std::exception& e) { if(bridge)bridge->failure(e.what()); }
}
UINT before_d3d11_present(IDXGISwapChain* chain,UINT interval) noexcept {
    auto bridge=MoonlightBridge::active();
    try {
        if(!bridge || !visible())return interval;
        auto path=bridge->takeReadback();if(path.empty())return interval;
        ComPtr<ID3D11Texture2D> target,staging;
        require(SUCCEEDED(chain->GetBuffer(0,IID_PPV_ARGS(&target))),-26,11,"D3D11 target unavailable");
        D3D11_TEXTURE2D_DESC desc{};target->GetDesc(&desc);
        auto format=desc.Format;
        desc.BindFlags=0;desc.MiscFlags=0;desc.Usage=D3D11_USAGE_STAGING;desc.CPUAccessFlags=D3D11_CPU_ACCESS_READ;
        ComPtr<ID3D11Device> device;target->GetDevice(&device);
        require(SUCCEEDED(device->CreateTexture2D(&desc,nullptr,&staging)),-26,11,"D3D11 readback allocation failed");
        ComPtr<ID3D11DeviceContext> context;device->GetImmediateContext(&context);context->CopyResource(staging.Get(),target.Get());
        D3D11_MAPPED_SUBRESOURCE mapped{};
        require(SUCCEEDED(context->Map(staging.Get(),0,D3D11_MAP_READ,0,&mapped)),-26,11,"D3D11 target readback failed");
        try {
            auto surface=pixels(int(desc.Width),int(desc.Height));
            for(UINT y=0;y<desc.Height;++y) {
                auto src=reinterpret_cast<const uint32_t*>(static_cast<const uint8_t*>(mapped.pData)+size_t(y)*mapped.RowPitch);
                auto dst=reinterpret_cast<uint32_t*>(static_cast<uint8_t*>(surface->pixels)+size_t(y)*surface->pitch);
                for(UINT x=0;x<desc.Width;++x) {
                    uint32_t v=src[x];
                    if(format==DXGI_FORMAT_R10G10B10A2_UNORM)dst[x]=0xff000000u|(((v&1023)*255/1023)<<16)|((((v>>10)&1023)*255/1023)<<8)|(((v>>20)&1023)*255/1023);
                    else if(format==DXGI_FORMAT_R8G8B8A8_UNORM)dst[x]=0xff000000u|((v&255)<<16)|(v&0xff00)|((v>>16)&255);
                    else dst[x]=v|0xff000000u;
                }
            }
            save(surface.get(),path);
        } catch(...) { context->Unmap(staging.Get(),0);throw; }
        context->Unmap(staging.Get(),0);
    } catch(const std::exception& e) { if(bridge)bridge->failure(e.what()); }
    return interval;
}
const RECT* before_d3d9_present(IDirect3DDevice9* device,const RECT* source) noexcept {
    auto bridge=MoonlightBridge::active();
    try {
        if(!bridge || !visible())return source;
        auto path=bridge->takeReadback();if(path.empty())return source;
        ComPtr<IDirect3DSurface9> target,copy;
        require(SUCCEEDED(device->GetBackBuffer(0,0,D3DBACKBUFFER_TYPE_MONO,&target)),-26,11,"D3D9 target unavailable");
        D3DSURFACE_DESC desc{};target->GetDesc(&desc);
        require(SUCCEEDED(device->CreateOffscreenPlainSurface(desc.Width,desc.Height,desc.Format,D3DPOOL_SYSTEMMEM,&copy,nullptr)),-26,11,"D3D9 readback allocation failed");
        require(SUCCEEDED(device->GetRenderTargetData(target.Get(),copy.Get())),-26,11,"D3D9 target readback failed");
        D3DLOCKED_RECT lock{};require(SUCCEEDED(copy->LockRect(&lock,nullptr,D3DLOCK_READONLY)),-26,11,"D3D9 readback lock failed");
        try {
            auto surface=pixels(int(desc.Width),int(desc.Height));
            for(UINT y=0;y<desc.Height;++y)std::memcpy(static_cast<uint8_t*>(surface->pixels)+size_t(y)*surface->pitch,static_cast<uint8_t*>(lock.pBits)+size_t(y)*lock.Pitch,size_t(desc.Width)*4);
            save(surface.get(),path);
        } catch(...) { copy->UnlockRect();throw; }
        copy->UnlockRect();
    } catch(const std::exception& e) { if(bridge)bridge->failure(e.what()); }
    return source;
}
void after_present(AVFrame* frame,HRESULT result) noexcept {
    // S_OK 才计为提交；遮挡与 WASSTILLDRAWING 均不递增。
    if(result!=S_OK || !visible())return;
    try { if(auto bridge=MoonlightBridge::active())bridge->presented(frame); }
    catch(...) {}
}
}
