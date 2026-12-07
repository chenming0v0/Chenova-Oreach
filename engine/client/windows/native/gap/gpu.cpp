// SPDX-License-Identifier: GPL-3.0-only
#include "gpu.h"
#include "gap_shader_source.h"
#include <d3d11.h>
#include <d3dcompiler.h>
#include <dxgi1_2.h>
#include <wrl/client.h>
#include <algorithm>
#include <cstring>

namespace oreach::windows::gap {
using Microsoft::WRL::ComPtr;
namespace {
struct Adapter {
    ComPtr<IDXGIAdapter1> adapter;
    DXGI_ADAPTER_DESC1 desc{};
    bool discreteVendor() const { return desc.VendorId == 0x1002 || desc.VendorId == 0x10de; }
};
struct Buffer {
    ComPtr<ID3D11Buffer> data;
    ComPtr<ID3D11ShaderResourceView> input;
    ComPtr<ID3D11UnorderedAccessView> output;
};
class Gpu final : public Backend {
    ComPtr<ID3D11Device> device_;
    ComPtr<ID3D11DeviceContext> context_;
    ComPtr<ID3D11ComputeShader> search_, warp_;
    ComPtr<ID3D11Buffer> shape_, readback_;
    Buffer old_, current_, field_, layer_;
    int width_ = 0, height_ = 0;
    std::string name_;

    bool buffer(Buffer& target, UINT count, UINT stride, bool write) {
        D3D11_BUFFER_DESC desc{};
        desc.ByteWidth = count * stride;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = write ? D3D11_BIND_UNORDERED_ACCESS : D3D11_BIND_SHADER_RESOURCE;
        desc.MiscFlags = D3D11_RESOURCE_MISC_BUFFER_STRUCTURED;
        desc.StructureByteStride = stride;
        target = {};
        if (FAILED(device_->CreateBuffer(&desc, nullptr, &target.data))) return false;
        if (write) return SUCCEEDED(device_->CreateUnorderedAccessView(target.data.Get(), nullptr, &target.output));
        return SUCCEEDED(device_->CreateShaderResourceView(target.data.Get(), nullptr, &target.input));
    }
    bool resize(int w, int h) {
        if (w == width_ && h == height_) return true;
        context_->ClearState();
        const UINT count = UINT(w * h);
        if (!buffer(old_, count, 4, false) || !buffer(current_, count, 4, false) ||
            !buffer(field_, count / 64 * 2, 16, true) || !buffer(layer_, count, 4, true)) return false;
        D3D11_BUFFER_DESC staging{};
        staging.ByteWidth = count * 4;
        staging.Usage = D3D11_USAGE_STAGING;
        staging.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        if (FAILED(device_->CreateBuffer(&staging, nullptr, readback_.ReleaseAndGetAddressOf()))) return false;
        width_ = w; height_ = h;
        return true;
    }
    void setShape(int lead) {
        const int values[] = {width_, height_, lead, 0};
        context_->UpdateSubresource(shape_.Get(), 0, nullptr, values, 0, 0);
        context_->CSSetConstantBuffers(0, 1, shape_.GetAddressOf());
    }
public:
    const std::string& name() const override { return name_; }
    bool open(const Adapter& item, const std::vector<uint8_t>& search, const std::vector<uint8_t>& warp) {
        constexpr D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_0};
        if (FAILED(D3D11CreateDevice(item.adapter.Get(), D3D_DRIVER_TYPE_UNKNOWN, nullptr, 0, levels, 1,
                    D3D11_SDK_VERSION, &device_, nullptr, &context_))) return false;
        D3D11_BUFFER_DESC desc{};
        desc.ByteWidth = 16; desc.BindFlags = D3D11_BIND_CONSTANT_BUFFER;
        if (FAILED(device_->CreateBuffer(&desc, nullptr, &shape_)) ||
            FAILED(device_->CreateComputeShader(search.data(), search.size(), nullptr, &search_)) ||
            FAILED(device_->CreateComputeShader(warp.data(), warp.size(), nullptr, &warp_))) return false;
        char label[512]{};
        WideCharToMultiByte(CP_UTF8, 0, item.desc.Description, -1, label, sizeof(label), nullptr, nullptr);
        name_ = std::string("D3D11: ") + label;
        return true;
    }
    bool estimate(const Image& previous, const Image& current) override {
        if (!resize(current.width, current.height)) return false;
        context_->UpdateSubresource(old_.data.Get(), 0, nullptr, previous.pixels.data(), 0, 0);
        context_->UpdateSubresource(current_.data.Get(), 0, nullptr, current.pixels.data(), 0, 0);
        setShape(0);
        ID3D11ShaderResourceView* sources[] = {old_.input.Get(), current_.input.Get()};
        context_->CSSetShaderResources(0, 2, sources);
        ID3D11UnorderedAccessView* outputs[] = {field_.output.Get(), layer_.output.Get()};
        context_->CSSetUnorderedAccessViews(0, 2, outputs, nullptr);
        context_->CSSetShader(search_.Get(), nullptr, 0);
        context_->Dispatch((width_ / 8 + 7) / 8, (height_ / 8 + 3) / 4, 2);
        return SUCCEEDED(device_->GetDeviceRemovedReason());
    }
    bool predict(const Image&, int lead256, std::vector<uint32_t>& pixels) override {
        setShape(lead256);
        context_->CSSetShader(warp_.Get(), nullptr, 0);
        context_->Dispatch(width_ / 8, height_ / 8, 1);
        context_->CopyResource(readback_.Get(), layer_.data.Get());
        pixels.resize(size_t(width_) * height_);
        D3D11_MAPPED_SUBRESOURCE map{};
        if (FAILED(context_->Map(readback_.Get(), 0, D3D11_MAP_READ, 0, &map))) return false;
        std::memcpy(pixels.data(), map.pData, pixels.size() * sizeof(uint32_t));
        context_->Unmap(readback_.Get(), 0);
        return true;
    }
};
struct Compiler {
    HMODULE module = LoadLibraryExW(L"d3dcompiler_47.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
    ~Compiler() { if (module) FreeLibrary(module); }
    bool compile(const char* entry, std::vector<uint8_t>& bytes) const {
        if (!module) return false;
        decltype(&D3DCompile) compile = nullptr;
        auto proc = GetProcAddress(module, "D3DCompile");
        static_assert(sizeof(proc) == sizeof(compile));
        std::memcpy(&compile, &proc, sizeof(proc));
        ComPtr<ID3DBlob> blob;
        if (!compile || FAILED(compile(shaderSource, sizeof(shaderSource) - 1, nullptr, nullptr, nullptr,
                                      entry, "cs_5_0", D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, &blob, nullptr))) return false;
        auto* begin = static_cast<const uint8_t*>(blob->GetBufferPointer());
        bytes.assign(begin, begin + blob->GetBufferSize());
        return true;
    }
};
}
NextAccelerator hardwareBackends(const char* preference) {
    const std::string mode = preference ? preference : "auto";
    if (mode == "cpu") return {};
    ComPtr<IDXGIFactory1> factory;
    if (FAILED(CreateDXGIFactory1(IID_PPV_ARGS(&factory)))) return {};
    std::vector<Adapter> devices;
    for (UINT i = 0; ; ++i) {
        Adapter entry;
        if (FAILED(factory->EnumAdapters1(i, &entry.adapter))) break;
        if (FAILED(entry.adapter->GetDesc1(&entry.desc)) || (entry.desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE)) continue;
        if ((mode == "amd" && entry.desc.VendorId != 0x1002) || (mode == "nvidia" && entry.desc.VendorId != 0x10de)) continue;
        devices.push_back(std::move(entry));
    }
    if (devices.empty()) return {};
    std::stable_sort(devices.begin(), devices.end(), [](const Adapter& a, const Adapter& b) {
        if (a.discreteVendor() != b.discreteVendor()) return a.discreteVendor();
        return a.desc.DedicatedVideoMemory > b.desc.DedicatedVideoMemory;
    });
    Compiler compiler;
    std::vector<uint8_t> search, warp;
    if (!compiler.compile("Search", search) || !compiler.compile("Warp", warp)) return {};
    return [devices = std::move(devices), search = std::move(search), warp = std::move(warp), index = size_t{0}]()
            mutable -> std::unique_ptr<Backend> {
        while (index < devices.size()) {
            auto gpu = std::make_unique<Gpu>();
            if (gpu->open(devices[index++], search, warp)) return gpu;
        }
        return {};
    };
}
}
