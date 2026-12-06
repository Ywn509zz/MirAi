#include "renderer.h"

#include <algorithm>
#include <cmath>
#include <d3dcompiler.h>
#include <wincodec.h>

#pragma comment(lib, "d3d11.lib")
#pragma comment(lib, "dxgi.lib")
#pragma comment(lib, "d2d1.lib")
#pragma comment(lib, "dwrite.lib")
#pragma comment(lib, "d3dcompiler.lib")
#pragma comment(lib, "windowscodecs.lib")

// ---------------------------------------------------------------- shaders

static const char* kShaders = R"(
Texture2D<float>  texY  : register(t0);
Texture2D<float2> texUV : register(t1);
Texture2D<float4> texMid : register(t2);
SamplerState lin : register(s0);
cbuffer C : register(b0) { float2 inSize; float2 texSize; float2 origin; float con; float pad; };

struct V { float4 pos : SV_Position; float2 uv : TEXCOORD; };
V vs(uint id : SV_VertexID) {
    V o;
    float2 p = float2((id << 1) & 2, id & 2);
    o.uv = p;
    o.pos = float4(p * float2(2, -2) + float2(-1, 1), 0, 1);
    return o;
}

// BT.601, plage limitée (ce que sortent les encodeurs des téléphones)
float3 rgb(float y, float2 c) {
    y = (y - 16.0 / 255.0) * 1.164;
    float u = c.x - 0.5, v = c.y - 0.5;
    return saturate(float3(y + 1.596 * v, y - 0.392 * u - 0.813 * v, y + 2.017 * u));
}

float lumaAt(float2 t) { return texY.SampleLevel(lin, t / texSize, 0); }

// Agrandissement Catmull-Rom en 9 lectures bilinéaires (luminance) ; chrominance bilinéaire.
float4 psUp(V i) : SV_Target {
    float2 pos = i.uv * inSize;
    float2 t1 = floor(pos - 0.5) + 0.5;
    float2 f = pos - t1;
    float2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    float2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    float2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    float2 w3 = f * f * (-0.5 + 0.5 * f);
    float2 w12 = w1 + w2;
    float2 t0 = t1 - 1.0, t3 = t1 + 2.0, t12 = t1 + w2 / w12;
    float y = 0;
    y += lumaAt(float2(t0.x,  t0.y))  * w0.x  * w0.y;
    y += lumaAt(float2(t12.x, t0.y))  * w12.x * w0.y;
    y += lumaAt(float2(t3.x,  t0.y))  * w3.x  * w0.y;
    y += lumaAt(float2(t0.x,  t12.y)) * w0.x  * w12.y;
    y += lumaAt(float2(t12.x, t12.y)) * w12.x * w12.y;
    y += lumaAt(float2(t3.x,  t12.y)) * w3.x  * w12.y;
    y += lumaAt(float2(t0.x,  t3.y))  * w0.x  * w3.y;
    y += lumaAt(float2(t12.x, t3.y))  * w12.x * w3.y;
    y += lumaAt(float2(t3.x,  t3.y))  * w3.x  * w3.y;
    float2 c = texUV.SampleLevel(lin, pos / texSize, 0);
    return float4(rgb(y, c), 1);
}

// RCAS (AMD FidelityFX FSR 1, licence MIT) : affûtage adapté au contraste local, sans halo.
float4 psSharp(V i) : SV_Target {
    int2 p = int2(i.pos.xy - origin);
    float3 b = texMid.Load(int3(p + int2(0, -1), 0)).rgb;
    float3 d = texMid.Load(int3(p + int2(-1, 0), 0)).rgb;
    float3 e = texMid.Load(int3(p, 0)).rgb;
    float3 f = texMid.Load(int3(p + int2(1, 0), 0)).rgb;
    float3 h = texMid.Load(int3(p + int2(0, 1), 0)).rgb;
    float3 mn4 = min(min(b, d), min(f, h));
    float3 mx4 = max(max(b, d), max(f, h));
    float3 hitMin = mn4 / (4.0 * mx4 + 1e-5);
    float3 hitMax = (1.0 - mx4) / (4.0 * mn4 - 4.0 - 1e-5);
    float3 lobeRGB = max(-hitMin, hitMax);
    float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * con;
    float3 c = (lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0);
    return float4(saturate(c), 1);
}
)";

struct CB { float inSize[2], texSize[2], origin[2], con, pad; };

bool Renderer::compile() {
    auto build = [](const char* entry, const char* target, ComPtr<ID3DBlob>& out) {
        ComPtr<ID3DBlob> err;
        HRESULT hr = D3DCompile(kShaders, strlen(kShaders), "station", nullptr, nullptr, entry, target,
                                D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, &out, &err);
        if (FAILED(hr)) Log("shader %s : %s", entry, err ? (const char*)err->GetBufferPointer() : "?");
        return SUCCEEDED(hr);
    };
    ComPtr<ID3DBlob> v, u, s;
    if (!build("vs", "vs_5_0", v) || !build("psUp", "ps_5_0", u) || !build("psSharp", "ps_5_0", s)) return false;
    device_->CreateVertexShader(v->GetBufferPointer(), v->GetBufferSize(), nullptr, &vs_);
    device_->CreatePixelShader(u->GetBufferPointer(), u->GetBufferSize(), nullptr, &psUp_);
    device_->CreatePixelShader(s->GetBufferPointer(), s->GetBufferSize(), nullptr, &psSharp_);
    D3D11_SAMPLER_DESC sd{};
    sd.Filter = D3D11_FILTER_MIN_MAG_MIP_LINEAR;
    sd.AddressU = sd.AddressV = sd.AddressW = D3D11_TEXTURE_ADDRESS_CLAMP;
    device_->CreateSamplerState(&sd, &sampler_);
    D3D11_BUFFER_DESC bd{ sizeof(CB), D3D11_USAGE_DEFAULT, D3D11_BIND_CONSTANT_BUFFER };
    device_->CreateBuffer(&bd, nullptr, &cbuf_);
    return true;
}

// ---------------------------------------------------------------- périphérique

bool Renderer::init() {
    UINT flags = D3D11_CREATE_DEVICE_BGRA_SUPPORT | D3D11_CREATE_DEVICE_VIDEO_SUPPORT;
    D3D_FEATURE_LEVEL levels[] = { D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0 };
    // Carte graphique la plus puissante (la RTX plutôt que l'Intel intégrée)
    ComPtr<IDXGIFactory6> f6;
    ComPtr<IDXGIAdapter1> adapter;
    if (SUCCEEDED(CreateDXGIFactory2(0, IID_PPV_ARGS(&f6))))
        f6->EnumAdapterByGpuPreference(0, DXGI_GPU_PREFERENCE_HIGH_PERFORMANCE, IID_PPV_ARGS(&adapter));
    HRESULT hr = D3D11CreateDevice(adapter.Get(), adapter ? D3D_DRIVER_TYPE_UNKNOWN : D3D_DRIVER_TYPE_HARDWARE,
                                   nullptr, flags, levels, 2, D3D11_SDK_VERSION, &device_, nullptr, &ctx_);
    if (FAILED(hr)) { Log("Direct3D 11 indisponible 0x%08lx", hr); return false; }
    if (adapter) {
        DXGI_ADAPTER_DESC1 d;
        adapter->GetDesc1(&d);
        Log("carte graphique : %s", U8(d.Description).c_str());
    }
    // Le décodeur (autre fil) et l'affichage partagent le périphérique.
    device_.As(&mt_);
    if (mt_) mt_->SetMultithreadProtected(TRUE);
    if (!compile()) return false;

    D2D1_FACTORY_OPTIONS o{};
    D2D1CreateFactory(D2D1_FACTORY_TYPE_MULTI_THREADED, __uuidof(ID2D1Factory1), &o, &d2dFactory_);
    ComPtr<IDXGIDevice> dxgi;
    device_.As(&dxgi);
    d2dFactory_->CreateDevice(dxgi.Get(), &d2dDevice_);
    d2dDevice_->CreateDeviceContext(D2D1_DEVICE_CONTEXT_OPTIONS_NONE, &d2dCtx_);
    DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory), (IUnknown**)dwrite_.GetAddressOf());
    return true;
}

bool Renderer::attach(HWND hwnd) {
    detach();
    hwnd_ = hwnd;
    ComPtr<IDXGIDevice> dxgi;
    device_.As(&dxgi);
    ComPtr<IDXGIAdapter> ad;
    dxgi->GetAdapter(&ad);
    ComPtr<IDXGIFactory2> fac;
    ad->GetParent(IID_PPV_ARGS(&fac));
    DXGI_SWAP_CHAIN_DESC1 sd{};
    sd.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    sd.SampleDesc.Count = 1;
    sd.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    sd.BufferCount = 2;
    sd.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;   // modèle « flip » : plein écran sans compositeur
    sd.AlphaMode = DXGI_ALPHA_MODE_IGNORE;
    if (FAILED(fac->CreateSwapChainForHwnd(device_.Get(), hwnd, &sd, nullptr, nullptr, &swap_))) {
        Log("swapchain impossible");
        return false;
    }
    fac->MakeWindowAssociation(hwnd, DXGI_MWA_NO_ALT_ENTER);
    swap_->GetContainingOutput(&output_);
    // Fréquence de l'écran
    DEVMODEW dm{ sizeof dm };
    HMONITOR mon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    MONITORINFOEXW mi{ sizeof mi };
    if (GetMonitorInfoW(mon, &mi) && EnumDisplaySettingsW(mi.szDevice, ENUM_CURRENT_SETTINGS, &dm) && dm.dmDisplayFrequency > 1)
        refresh_ = dm.dmDisplayFrequency;
    Log("écran à %.0f Hz", refresh_);
    running_ = true;
    dirty_ = true;
    thread_ = std::thread([this] { loop(); });
    return true;
}

void Renderer::detach() {
    running_ = false;
    if (thread_.joinable()) thread_.join();
    if (mt_) mt_->Enter();
    swap_.Reset();
    output_.Reset();
    mid_.Reset(); midRtv_.Reset(); midSrv_.Reset();
    midW_ = midH_ = 0;
    if (ctx_) { ctx_->ClearState(); ctx_->Flush(); }
    if (mt_) mt_->Leave();
    clearQueue();
    hwnd_ = nullptr;
}

void Renderer::clearQueue() {
    std::lock_guard<std::mutex> g(lock_);
    queue_.clear();
    offsets_.clear();
    minOffset_ = 1e9;
    lastPts_ = -1;
}

// ---------------------------------------------------------------- réserve d'images

bool Renderer::ensureSlots(UINT w, UINT h) {
    if (!slots_.empty() && slots_[0]->w == w && slots_[0]->h == h) return true;
    queue_.clear();
    std::vector<SlotP> fresh;
    for (int i = 0; i < 8; i++) {
        auto s = std::make_shared<Slot>();
        D3D11_TEXTURE2D_DESC td{};
        td.Width = w; td.Height = h; td.MipLevels = 1; td.ArraySize = 1;
        td.Format = DXGI_FORMAT_NV12;
        td.SampleDesc.Count = 1;
        td.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        if (FAILED(device_->CreateTexture2D(&td, nullptr, &s->tex))) { Log("texture NV12 impossible"); return false; }
        D3D11_SHADER_RESOURCE_VIEW_DESC vd{};
        vd.ViewDimension = D3D11_SRV_DIMENSION_TEXTURE2D;
        vd.Texture2D.MipLevels = 1;
        vd.Format = DXGI_FORMAT_R8_UNORM;
        device_->CreateShaderResourceView(s->tex.Get(), &vd, &s->y);
        vd.Format = DXGI_FORMAT_R8G8_UNORM;
        device_->CreateShaderResourceView(s->tex.Get(), &vd, &s->uv);
        s->w = w; s->h = h;
        fresh.push_back(s);
    }
    slots_.swap(fresh);   // l'image affichée reste valable tant que l'affichage la tient
    return true;
}

void Renderer::submit(ID3D11Texture2D* tex, UINT sub, UINT texW, UINT texH, int64_t ptsUs, double arrival) {
    double pts = ptsUs / 1e6;
    SlotP slot;
    {
        std::lock_guard<std::mutex> g(lock_);
        if (lastPts_ >= 0 && (pts < lastPts_ || pts - lastPts_ > 2)) {
            // Encodeur relancé (nouvelle taille…) : on repart de zéro.
            queue_.clear(); offsets_.clear(); minOffset_ = 1e9;
        }
        lastPts_ = pts;
        // Tampon adaptatif : retard = 90e centile des à-coups récents (entre 12 et 80 ms).
        double off = arrival - pts;
        offsets_.push_back(off);
        if (offsets_.size() > 150) offsets_.erase(offsets_.begin());
        minOffset_ = *std::min_element(offsets_.begin(), offsets_.end());
        std::vector<double> j;
        for (double o : offsets_) j.push_back(o - minOffset_);
        std::sort(j.begin(), j.end());
        double p90 = j[std::min(j.size() - 1, (size_t)(j.size() * 0.9))];
        double target = std::min(0.08, std::max(0.012, p90 + 0.004));
        delay_ += (target - delay_) * (target > delay_ ? 0.3 : 0.02);

        if (!ensureSlots(texW, texH)) return;
        for (auto& s : slots_) if (s.use_count() == 1) { slot = s; break; }
        if (!slot) {                       // tampon plein : on lâche la plus vieille
            slot = queue_.front();
            queue_.erase(queue_.begin());
        }
    }
    // Copie hors du verrou du tampon (l'ordre des verrous reste : périphérique puis tampon).
    if (mt_) mt_->Enter();
    ctx_->CopySubresourceRegion(slot->tex.Get(), 0, 0, 0, 0, tex, sub, nullptr);
    if (mt_) mt_->Leave();
    slot->pts = ptsUs;
    std::lock_guard<std::mutex> g(lock_);
    queue_.push_back(slot);
}

// ---------------------------------------------------------------- boucle d'affichage

void Renderer::loop() {
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_HIGHEST);
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    int shown = 0;
    double rateT = Now();
    while (running_) {
        // Cadence : un tour par rafraîchissement de l'écran.
        if (!output_ || FAILED(output_->WaitForVBlank())) Sleep(4);
        double now = Now();
        bool picked = false;
        SlotP cur;
        {
            std::lock_guard<std::mutex> g(lock_);
            if (!queue_.empty() && minOffset_ < 1e8) {
                double due = now - minOffset_ - delay_;
                size_t late = 0;
                while (late < queue_.size() && queue_[late]->pts / 1e6 <= due) late++;
                if (late > 0) {
                    // Une image par rafraîchissement, dans l'ordre ; on ne saute que pour rattraper.
                    size_t i = late > 2 ? late - 2 : 0;
                    current_ = queue_[i];
                    queue_.erase(queue_.begin(), queue_.begin() + i + 1);
                    picked = true;
                }
            }
            cur = current_;
        }
        if (picked) shown++;
        if (now - rateT >= 1) { shownRate_ = shown; shown = 0; rateT = now; }
        if (!picked && !dirty_) continue;
        dirty_ = false;
        if (mt_) mt_->Enter();
        render(cur);
        if (mt_) mt_->Leave();
        swap_->Present(0, 0);
        saveSnapshot();
    }
    CoUninitialize();
}

void Renderer::videoRect(float& x, float& y, float& w, float& h) const { x = vx_; y = vy_; w = vw_; h = vh_; }

void Renderer::render(const SlotP& s) {
    if (resize_) {
        resize_ = false;
        d2dCtx_->SetTarget(nullptr);
        ctx_->OMSetRenderTargets(0, nullptr, nullptr);
        swap_->ResizeBuffers(0, 0, 0, DXGI_FORMAT_UNKNOWN, 0);
    }
    ComPtr<ID3D11Texture2D> back;
    swap_->GetBuffer(0, IID_PPV_ARGS(&back));
    D3D11_TEXTURE2D_DESC bd;
    back->GetDesc(&bd);
    ComPtr<ID3D11RenderTargetView> rtv;
    device_->CreateRenderTargetView(back.Get(), nullptr, &rtv);
    float clear[4] = { 0.012f, 0.016f, 0.10f, 1 };
    ctx_->ClearRenderTargetView(rtv.Get(), clear);

    if (s && vidW_ && vidH_) {
        // Proportions gardées, vidéo centrée
        float k = std::min((float)bd.Width / vidW_, (float)bd.Height / vidH_);
        float w = std::round(vidW_ * k), h = std::round(vidH_ * k);
        float x = std::round((bd.Width - w) / 2), y = std::round((bd.Height - h) / 2);
        vx_ = x; vy_ = y; vw_ = w; vh_ = h;
        if (midW_ != (UINT)w || midH_ != (UINT)h) {
            D3D11_TEXTURE2D_DESC td{};
            td.Width = (UINT)w; td.Height = (UINT)h; td.MipLevels = 1; td.ArraySize = 1;
            td.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
            td.SampleDesc.Count = 1;
            td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
            mid_.Reset(); midRtv_.Reset(); midSrv_.Reset();
            device_->CreateTexture2D(&td, nullptr, &mid_);
            device_->CreateRenderTargetView(mid_.Get(), nullptr, &midRtv_);
            device_->CreateShaderResourceView(mid_.Get(), nullptr, &midSrv_);
            midW_ = (UINT)w; midH_ = (UINT)h;
        }
        CB cb{ { (float)vidW_, (float)vidH_ }, { (float)s->w, (float)s->h }, { x, y },
               std::exp2(-(k > 1.05f ? 0.4f : 1.6f)), 0 };
        ctx_->UpdateSubresource(cbuf_.Get(), 0, nullptr, &cb, 0, 0);
        ctx_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        ctx_->IASetInputLayout(nullptr);
        ctx_->VSSetShader(vs_.Get(), nullptr, 0);
        ctx_->PSSetConstantBuffers(0, 1, cbuf_.GetAddressOf());
        ctx_->PSSetSamplers(0, 1, sampler_.GetAddressOf());

        // 1. agrandissement vers la texture intermédiaire
        D3D11_VIEWPORT vp1{ 0, 0, w, h, 0, 1 };
        ctx_->RSSetViewports(1, &vp1);
        ctx_->OMSetRenderTargets(1, midRtv_.GetAddressOf(), nullptr);
        ID3D11ShaderResourceView* srcs[2] = { s->y.Get(), s->uv.Get() };
        ctx_->PSSetShaderResources(0, 2, srcs);
        ctx_->PSSetShader(psUp_.Get(), nullptr, 0);
        ctx_->Draw(3, 0);

        // 2. affûtage RCAS vers l'écran
        ID3D11ShaderResourceView* none[2] = { nullptr, nullptr };
        ctx_->PSSetShaderResources(0, 2, none);
        D3D11_VIEWPORT vp2{ x, y, w, h, 0, 1 };
        ctx_->RSSetViewports(1, &vp2);
        ctx_->OMSetRenderTargets(1, rtv.GetAddressOf(), nullptr);
        ctx_->PSSetShaderResources(2, 1, midSrv_.GetAddressOf());
        ctx_->PSSetShader(psSharp_.Get(), nullptr, 0);
        ctx_->Draw(3, 0);
        ID3D11ShaderResourceView* none1[1] = { nullptr };
        ctx_->PSSetShaderResources(2, 1, none1);
    }
    ctx_->OMSetRenderTargets(0, nullptr, nullptr);

    // Calque d'interface (Direct2D) : barre, statistiques
    Overlay ov;
    { std::lock_guard<std::mutex> g(overlayLock_); ov = overlay_; }
    if (ov) {
        ComPtr<IDXGISurface> surf;
        back.As(&surf);
        D2D1_BITMAP_PROPERTIES1 bp = D2D1::BitmapProperties1(
            D2D1_BITMAP_OPTIONS_TARGET | D2D1_BITMAP_OPTIONS_CANNOT_DRAW,
            D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_IGNORE), 96, 96);
        ComPtr<ID2D1Bitmap1> bmp;
        if (SUCCEEDED(d2dCtx_->CreateBitmapFromDxgiSurface(surf.Get(), &bp, &bmp))) {
            d2dCtx_->SetTarget(bmp.Get());
            d2dCtx_->BeginDraw();
            ov(d2dCtx_.Get(), (float)bd.Width, (float)bd.Height, dpiScale_);
            d2dCtx_->EndDraw();
            d2dCtx_->SetTarget(nullptr);
        }
    }
}

// ---------------------------------------------------------------- capture (mode test)

void Renderer::saveSnapshot() {
    std::wstring path;
    { std::lock_guard<std::mutex> g(snapLock_); path.swap(snapPath_); }
    if (path.empty()) return;
    ComPtr<ID3D11Texture2D> back;
    swap_->GetBuffer(0, IID_PPV_ARGS(&back));
    D3D11_TEXTURE2D_DESC d;
    back->GetDesc(&d);
    d.Usage = D3D11_USAGE_STAGING; d.BindFlags = 0; d.CPUAccessFlags = D3D11_CPU_ACCESS_READ; d.MiscFlags = 0;
    ComPtr<ID3D11Texture2D> st;
    if (FAILED(device_->CreateTexture2D(&d, nullptr, &st))) return;
    if (mt_) mt_->Enter();
    ctx_->CopyResource(st.Get(), back.Get());
    D3D11_MAPPED_SUBRESOURCE m;
    HRESULT hr = ctx_->Map(st.Get(), 0, D3D11_MAP_READ, 0, &m);
    if (SUCCEEDED(hr)) {
        ComPtr<IWICImagingFactory> wic;
        CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&wic));
        ComPtr<IWICStream> stream;
        ComPtr<IWICBitmapEncoder> enc;
        ComPtr<IWICBitmapFrameEncode> fr;
        if (wic && SUCCEEDED(wic->CreateStream(&stream)) && SUCCEEDED(stream->InitializeFromFilename(path.c_str(), GENERIC_WRITE)) &&
            SUCCEEDED(wic->CreateEncoder(GUID_ContainerFormatPng, nullptr, &enc))) {
            enc->Initialize(stream.Get(), WICBitmapEncoderNoCache);
            enc->CreateNewFrame(&fr, nullptr);
            fr->Initialize(nullptr);
            fr->SetSize(d.Width, d.Height);
            WICPixelFormatGUID pf = GUID_WICPixelFormat32bppBGRA;
            fr->SetPixelFormat(&pf);
            fr->WritePixels(d.Height, m.RowPitch, m.RowPitch * d.Height, (BYTE*)m.pData);
            fr->Commit();
            enc->Commit();
            Log("capture %s", U8(path).c_str());
        }
        ctx_->Unmap(st.Get(), 0);
    }
    if (mt_) mt_->Leave();
}
