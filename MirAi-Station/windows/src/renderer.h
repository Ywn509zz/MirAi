// Affichage : NV12 → RGB, super résolution (Catmull-Rom + RCAS de FidelityFX FSR 1)
// sur la carte graphique, cadencé sur l'écran avec un petit tampon adaptatif.
#pragma once
#include "common.h"

#include <d2d1_1.h>
#include <d3d11_1.h>
#include <dwrite.h>
#include <dxgi1_6.h>
#include <memory>

class Renderer {
public:
    using Overlay = std::function<void(ID2D1DeviceContext* dc, float w, float h, float dpiScale)>;

    bool init();
    ID3D11Device* device() const { return device_.Get(); }
    ID2D1Factory1* d2d() const { return d2dFactory_.Get(); }
    IDWriteFactory* dwrite() const { return dwrite_.Get(); }

    bool attach(HWND hwnd);
    void detach();
    void resized() { resize_ = true; dirty_ = true; }
    void invalidate() { dirty_ = true; }
    void setOverlay(Overlay o) { std::lock_guard<std::mutex> g(overlayLock_); overlay_ = std::move(o); }
    void setDpiScale(float s) { dpiScale_ = s; }

    // Image décodée (texture du décodeur) : copiée dans notre réserve, rangée dans le tampon.
    void submit(ID3D11Texture2D* tex, UINT sub, UINT texW, UINT texH, int64_t ptsUs, double arrival);
    void setVideoSize(UINT w, UINT h) { vidW_ = w; vidH_ = h; }
    void clearQueue();

    double bufferDelay() const { return delay_; }
    int shownPerSecond() const { return shownRate_; }
    double refreshHz() const { return refresh_; }
    // Rectangle de la vidéo dans la fenêtre (pixels), pour placer la souris.
    void videoRect(float& x, float& y, float& w, float& h) const;
    // Capture (mode test) : enregistre la prochaine image affichée en PNG.
    void snapshot(const std::wstring& path) { std::lock_guard<std::mutex> g(snapLock_); snapPath_ = path; }

private:
    struct Slot {
        ComPtr<ID3D11Texture2D> tex;
        ComPtr<ID3D11ShaderResourceView> y, uv;
        UINT w = 0, h = 0;
        int64_t pts = 0;
    };
    using SlotP = std::shared_ptr<Slot>;   // libre quand seule la réserve la tient
    void loop();
    bool ensureSlots(UINT w, UINT h);
    bool compile();
    void render(const SlotP& s);
    void saveSnapshot();

    ComPtr<ID3D11Device> device_;
    ComPtr<ID3D11DeviceContext> ctx_;
    ComPtr<ID3D10Multithread> mt_;
    ComPtr<IDXGISwapChain1> swap_;
    ComPtr<IDXGIOutput> output_;
    ComPtr<ID3D11VertexShader> vs_;
    ComPtr<ID3D11PixelShader> psUp_, psSharp_;
    ComPtr<ID3D11SamplerState> sampler_;
    ComPtr<ID3D11Buffer> cbuf_;
    ComPtr<ID3D11Texture2D> mid_;
    ComPtr<ID3D11RenderTargetView> midRtv_;
    ComPtr<ID3D11ShaderResourceView> midSrv_;
    UINT midW_ = 0, midH_ = 0;
    ComPtr<ID2D1Factory1> d2dFactory_;
    ComPtr<ID2D1Device> d2dDevice_;
    ComPtr<ID2D1DeviceContext> d2dCtx_;
    ComPtr<IDWriteFactory> dwrite_;

    HWND hwnd_ = nullptr;
    std::thread thread_;
    std::atomic<bool> running_{ false }, resize_{ false }, dirty_{ true };
    float dpiScale_ = 1;
    double refresh_ = 60;

    std::mutex lock_;                 // réserve + tampon
    std::vector<SlotP> slots_;
    std::vector<SlotP> queue_;
    SlotP current_;
    std::vector<double> offsets_;
    double minOffset_ = 1e9, delay_ = 0.02, lastPts_ = -1;
    UINT vidW_ = 0, vidH_ = 0;
    std::atomic<int> shownRate_{ 0 };

    std::mutex overlayLock_;
    Overlay overlay_;
    std::mutex snapLock_;
    std::wstring snapPath_;
    float vx_ = 0, vy_ = 0, vw_ = 0, vh_ = 0;
};
