// SPDX-License-Identifier: GPL-3.0-only
// 设备与窗口关联原则参考 Moonlight Qt d3d11va.cpp；呈现明确检查 HRESULT。
#include "renderer_d3d11.h"
#include <algorithm>
namespace oreach::windows {
template<class T> struct ComRelease { void operator()(T* p) const { if (p) p->Release(); } };
template<class T> using ComPtr = std::unique_ptr<T,ComRelease<T>>;
D3dRenderer::D3dRenderer(HWND hwnd) : hwnd_(hwnd) {
    DXGI_SWAP_CHAIN_DESC desc{}; desc.BufferDesc.Format=DXGI_FORMAT_B8G8R8A8_UNORM;
    desc.SampleDesc.Count=1; desc.BufferUsage=DXGI_USAGE_RENDER_TARGET_OUTPUT; desc.BufferCount=2;
    desc.OutputWindow=hwnd; desc.Windowed=TRUE; desc.SwapEffect=DXGI_SWAP_EFFECT_DISCARD;
    HRESULT hr=D3D11CreateDeviceAndSwapChain(nullptr,D3D_DRIVER_TYPE_HARDWARE,nullptr,D3D11_CREATE_DEVICE_BGRA_SUPPORT,
        nullptr,0,D3D11_SDK_VERSION,&desc,&swapchain_,&device_,nullptr,&context_);
    if (FAILED(hr)) {
        if(swapchain_) swapchain_->Release(); if(context_) context_->Release(); if(device_) device_->Release();
        throw Failure(-12,11,"D3D11 renderer unavailable");
    }
    IDXGIFactory* raw=nullptr;
    if(SUCCEEDED(swapchain_->GetParent(__uuidof(IDXGIFactory),reinterpret_cast<void**>(&raw)))) {
        ComPtr<IDXGIFactory> factory(raw); factory->MakeWindowAssociation(hwnd,DXGI_MWA_NO_WINDOW_CHANGES);
    }
}
D3dRenderer::~D3dRenderer() {
    if(swapchain_) swapchain_->Release(); if(context_) context_->Release(); if(device_) device_->Release();
    sws_freeContext(scaler_);
}
bool D3dRenderer::present(const Decoded& d, SDL_Rect& rectangle, const std::wstring& screenshot) {
    RECT client{}; require(GetClientRect(hwnd_,&client)!=FALSE,-7,11,"D3D11 HWND lost");
    int w=client.right-client.left,h=client.bottom-client.top;
    if(w<=0 || h<=0 || !IsWindowVisible(hwnd_) || IsIconic(GetAncestor(hwnd_,GA_ROOT))) return false;
    HRESULT test=swapchain_->Present(0,DXGI_PRESENT_TEST);
    if(test==DXGI_STATUS_OCCLUDED) return false;
    require(SUCCEEDED(test),-25,11,"D3D11 device lost");
    if(w!=width_ || h!=height_) {
        require(SUCCEEDED(swapchain_->ResizeBuffers(0,w,h,DXGI_FORMAT_UNKNOWN,0)),-25,11,"D3D11 resize failed");
        width_=w;height_=h;pixels_.resize(size_t(w)*h*4);
    }
    AVFrame* f=d.frame.get();
    double ratio=std::min(double(w)/f->width,double(h)/f->height);
    rectangle={0,0,std::max(1,int(f->width*ratio)),std::max(1,int(f->height*ratio))};
    rectangle.x=(w-rectangle.w)/2;rectangle.y=(h-rectangle.h)/2;
    std::fill(pixels_.begin(),pixels_.end(),0);
    scaler_=sws_getCachedContext(scaler_,f->width,f->height,AVPixelFormat(f->format),rectangle.w,rectangle.h,AV_PIX_FMT_BGRA,SWS_BILINEAR,nullptr,nullptr,nullptr);
    require(scaler_!=nullptr,-25,11,"D3D11 color conversion unavailable");
    bool full=f->color_range==AVCOL_RANGE_JPEG || f->format==AV_PIX_FMT_YUVJ420P;
    int cs=d.tag.colorspace==2?SWS_CS_BT2020:d.tag.colorspace==1?SWS_CS_ITU709:SWS_CS_ITU601;
    require(sws_setColorspaceDetails(scaler_,sws_getCoefficients(cs),full,sws_getCoefficients(cs),1,0,1<<16,1<<16)>=0,-25,11,"D3D11 colorspace conversion failed");
    uint8_t* dst[4]{pixels_.data()+(size_t(rectangle.y)*w+rectangle.x)*4};int strides[4]{w*4};
    require(sws_scale(scaler_,f->data,f->linesize,0,f->height,dst,strides)==rectangle.h,-25,11,"D3D11 conversion failed");
    ID3D11Texture2D* raw=nullptr;
    require(SUCCEEDED(swapchain_->GetBuffer(0,__uuidof(ID3D11Texture2D),reinterpret_cast<void**>(&raw))),-25,11,"D3D11 backbuffer unavailable");
    ComPtr<ID3D11Texture2D> backbuffer(raw);
    context_->UpdateSubresource(backbuffer.get(),0,nullptr,pixels_.data(),w*4,0);
    if(!screenshot.empty()) {
        D3D11_TEXTURE2D_DESC desc{};backbuffer->GetDesc(&desc);
        desc.Usage=D3D11_USAGE_STAGING;desc.BindFlags=0;desc.CPUAccessFlags=D3D11_CPU_ACCESS_READ;desc.MiscFlags=0;
        raw=nullptr;require(SUCCEEDED(device_->CreateTexture2D(&desc,nullptr,&raw)),-26,11,"D3D11 readback texture failed");
        ComPtr<ID3D11Texture2D> staging(raw);context_->CopyResource(staging.get(),backbuffer.get());
        D3D11_MAPPED_SUBRESOURCE mapped{};
        require(SUCCEEDED(context_->Map(staging.get(),0,D3D11_MAP_READ,0,&mapped)),-26,11,"D3D11 readback map failed");
        SDL_Surface* surface=SDL_CreateRGBSurfaceWithFormatFrom(mapped.pData,w,h,32,int(mapped.RowPitch),SDL_PIXELFORMAT_ARGB8888);
        try { require(surface!=nullptr,-26,11,"D3D11 readback surface failed");save_surface_bmp(surface,screenshot); }
        catch(...) { if(surface) SDL_FreeSurface(surface);context_->Unmap(staging.get(),0);throw; }
        SDL_FreeSurface(surface);context_->Unmap(staging.get(),0);
    }
    HRESULT hr=swapchain_->Present(0,0);
    if(hr==DXGI_STATUS_OCCLUDED || hr==DXGI_ERROR_WAS_STILL_DRAWING) return false;
    require(hr==S_OK,-25,11,"D3D11 present failed");
    return true;
}
}
