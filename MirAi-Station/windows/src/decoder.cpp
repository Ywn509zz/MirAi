#include "decoder.h"

#include <codecapi.h>
#include <mfapi.h>
#include <mferror.h>
#include <wmcodecdsp.h>

#pragma comment(lib, "mfplat.lib")
#pragma comment(lib, "mfuuid.lib")
#pragma comment(lib, "mf.lib")
#pragma comment(lib, "wmcodecdspuuid.lib")

Decoder::~Decoder() { mft_.Reset(); manager_.Reset(); }

bool Decoder::init(ID3D11Device* device) {
    device_ = device;
    static bool started = SUCCEEDED(MFStartup(MF_VERSION, MFSTARTUP_LITE));
    if (!started) return false;
    if (FAILED(MFCreateDXGIDeviceManager(&token_, &manager_))) return false;
    return SUCCEEDED(manager_->ResetDevice(device, token_));
}

void Decoder::reset() {
    mft_.Reset();
    needConfig_ = true;
}

bool Decoder::create() {
    mft_.Reset();
    if (FAILED(CoCreateInstance(CLSID_CMSH264DecoderMFT, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&mft_)))) {
        Log("décodeur H.264 introuvable");
        return false;
    }
    ComPtr<IMFAttributes> attrs;
    if (SUCCEEDED(mft_->GetAttributes(&attrs))) {
        attrs->SetUINT32(CODECAPI_AVLowLatencyMode, TRUE);   // une image entre, une image sort
        attrs->SetUINT32(MF_LOW_LATENCY, TRUE);
        UINT32 aware = 0;
        attrs->GetUINT32(MF_SA_D3D11_AWARE, &aware);
        if (aware && FAILED(mft_->ProcessMessage(MFT_MESSAGE_SET_D3D_MANAGER, (ULONG_PTR)manager_.Get())))
            Log("décodage matériel indisponible, décodage logiciel");
    }
    ComPtr<IMFMediaType> in;
    MFCreateMediaType(&in);
    in->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    in->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_H264);
    in->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
    if (width_ && height_) MFSetAttributeSize(in.Get(), MF_MT_FRAME_SIZE, width_, height_);
    if (FAILED(mft_->SetInputType(0, in.Get(), 0))) { Log("type d'entrée refusé"); return false; }
    if (!setOutputNV12()) { Log("sortie NV12 refusée"); return false; }
    mft_->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
    mft_->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
    MFT_OUTPUT_STREAM_INFO info{};
    mft_->GetOutputStreamInfo(0, &info);
    providesSamples_ = (info.dwFlags & (MFT_OUTPUT_STREAM_PROVIDES_SAMPLES | MFT_OUTPUT_STREAM_CAN_PROVIDE_SAMPLES)) != 0;
    Log("décodeur prêt %ux%u (%s)", width_, height_, providesSamples_ ? "GPU" : "mémoire");
    return true;
}

bool Decoder::setOutputNV12() {
    for (DWORD i = 0;; i++) {
        ComPtr<IMFMediaType> t;
        if (FAILED(mft_->GetOutputAvailableType(0, i, &t))) return false;
        GUID sub{};
        t->GetGUID(MF_MT_SUBTYPE, &sub);
        if (sub == MFVideoFormat_NV12) {
            if (FAILED(mft_->SetOutputType(0, t.Get(), 0))) return false;
            MFGetAttributeSize(t.Get(), MF_MT_FRAME_SIZE, &outW_, &outH_);
            return true;
        }
    }
}

void Decoder::config(const uint8_t* data, size_t n) {
    config_.assign(data, data + n);
    needConfig_ = true;
}

void Decoder::frame(const uint8_t* data, size_t n, int64_t ptsUs, bool key, const Output& out) {
    if (!mft_) {
        if (!key) return;                // attendre une image clé
        if (!create()) return;
    }
    std::vector<uint8_t> buf;
    const uint8_t* p = data;
    size_t len = n;
    if (needConfig_ && key && !config_.empty()) {
        buf.reserve(config_.size() + n);
        buf.insert(buf.end(), config_.begin(), config_.end());
        buf.insert(buf.end(), data, data + n);
        p = buf.data();
        len = buf.size();
        needConfig_ = false;
    }
    ComPtr<IMFMediaBuffer> mb;
    if (FAILED(MFCreateMemoryBuffer((DWORD)len, &mb))) return;
    BYTE* dst = nullptr;
    mb->Lock(&dst, nullptr, nullptr);
    memcpy(dst, p, len);
    mb->Unlock();
    mb->SetCurrentLength((DWORD)len);
    ComPtr<IMFSample> s;
    MFCreateSample(&s);
    s->AddBuffer(mb.Get());
    s->SetSampleTime(ptsUs * 10);
    if (key) s->SetUINT32(MFSampleExtension_CleanPoint, TRUE);

    HRESULT hr = mft_->ProcessInput(0, s.Get(), 0);
    if (hr == MF_E_NOTACCEPTING) {
        drain(out);
        hr = mft_->ProcessInput(0, s.Get(), 0);
    }
    if (FAILED(hr)) { Log("ProcessInput 0x%08lx", hr); return; }
    drain(out);
}

void Decoder::drain(const Output& out) {
    for (int guard = 0; guard < 8; guard++) {
        MFT_OUTPUT_DATA_BUFFER ob{};
        ob.dwStreamID = 0;
        ComPtr<IMFSample> own;
        if (!providesSamples_) {
            MFT_OUTPUT_STREAM_INFO info{};
            mft_->GetOutputStreamInfo(0, &info);
            ComPtr<IMFMediaBuffer> b;
            MFCreateMemoryBuffer(info.cbSize, &b);
            MFCreateSample(&own);
            own->AddBuffer(b.Get());
            ob.pSample = own.Get();
        }
        DWORD status = 0;
        HRESULT hr = mft_->ProcessOutput(0, 1, &ob, &status);
        if (ob.pEvents) ob.pEvents->Release();
        if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) return;
        if (hr == MF_E_TRANSFORM_STREAM_CHANGE) {
            setOutputNV12();
            Log("flux vidéo : %ux%u", outW_, outH_);
            continue;
        }
        if (FAILED(hr)) { Log("ProcessOutput 0x%08lx", hr); return; }
        IMFSample* sample = ob.pSample;
        LONGLONG t = 0;
        sample->GetSampleTime(&t);
        ComPtr<IMFMediaBuffer> b;
        if (SUCCEEDED(sample->GetBufferByIndex(0, &b))) {
            ComPtr<IMFDXGIBuffer> dx;
            if (SUCCEEDED(b.As(&dx))) {
                ComPtr<ID3D11Texture2D> tex;
                UINT sub = 0;
                if (SUCCEEDED(dx->GetResource(IID_PPV_ARGS(&tex))) && SUCCEEDED(dx->GetSubresourceIndex(&sub)))
                    out(tex.Get(), sub, outW_, outH_, t / 10);
            }
        }
        if (providesSamples_) sample->Release();
    }
}
