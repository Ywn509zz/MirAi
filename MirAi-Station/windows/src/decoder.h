// Décodage H.264 par la carte graphique (Media Foundation + DXVA, basse latence).
// Les images décodées restent sur le GPU (textures NV12 Direct3D 11).
#pragma once
#include "common.h"

#include <d3d11.h>
#include <mfidl.h>
#include <mftransform.h>

class Decoder {
public:
    using Output = std::function<void(ID3D11Texture2D* tex, UINT sub, UINT texW, UINT texH, int64_t ptsUs)>;
    ~Decoder();
    bool init(ID3D11Device* device);
    // Paquet Annex B (SPS/PPS inclus dans le paquet de config, gardé pour la prochaine image clé).
    void config(const uint8_t* data, size_t n);
    void frame(const uint8_t* data, size_t n, int64_t ptsUs, bool key, const Output& out);
    void reset();   // nouvelle taille : décodeur recréé à la prochaine image clé
    void setSize(UINT w, UINT h) { width_ = w; height_ = h; }

private:
    bool create();
    bool setOutputNV12();
    void drain(const Output& out);

    ComPtr<ID3D11Device> device_;
    ComPtr<IMFDXGIDeviceManager> manager_;
    UINT token_ = 0;
    ComPtr<IMFTransform> mft_;
    std::vector<uint8_t> config_;
    bool needConfig_ = true;
    bool providesSamples_ = true;
    UINT width_ = 0, height_ = 0, outW_ = 0, outH_ = 0;
};
