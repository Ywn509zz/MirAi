// Interface dessinée avec Direct2D / DirectWrite (même style que l'app Mac).
#pragma once
#include "adb.h"

#include <d2d1_1.h>
#include <dwrite.h>

namespace Palette {
    const D2D1_COLOR_F night{ 0.012f, 0.016f, 0.10f, 1 };
    const D2D1_COLOR_F abyss{ 0.03f, 0.04f, 0.24f, 1 };
    const D2D1_COLOR_F lilac{ 0.85f, 0.55f, 1.0f, 1 };
    const D2D1_COLOR_F text{ 0.95f, 0.96f, 1.0f, 1 };
    const D2D1_COLOR_F muted{ 0.86f, 0.89f, 1.0f, 0.62f };
    const D2D1_COLOR_F card{ 1, 1, 1, 0.06f };
    const D2D1_COLOR_F line{ 0.86f, 0.89f, 1.0f, 0.14f };
}

struct Hit { D2D1_RECT_F r; int id; };

// Identifiants des zones cliquables de l'accueil
enum : int {
    kCard = 100, kFps = 200, kQuality = 300, kRender = 400,
    kPanel = 500, kBoost = 501, kConnect = 600, kPair = 700,
};

struct HomeState {
    std::vector<Device> devices;
    int picked = -1;
    int hover = -1;
    std::wstring message;
    bool adbMissing = false;
};

// Polices et pinceaux partagés
struct Ui {
    bool init(ID2D1Factory1* d2d, IDWriteFactory* dw);
    IDWriteTextFormat* fmt(float size, DWRITE_FONT_WEIGHT w, bool icons = false);
    void text(ID2D1RenderTarget* rt, const std::wstring& s, float size, DWRITE_FONT_WEIGHT w, D2D1_COLOR_F c,
              D2D1_RECT_F box, DWRITE_TEXT_ALIGNMENT align = DWRITE_TEXT_ALIGNMENT_LEADING, bool icons = false);
    ComPtr<ID2D1Factory1> d2d;
    ComPtr<IDWriteFactory> dw;
    std::wstring iconFont;
private:
    struct F { float size; DWRITE_FONT_WEIGHT w; bool icons; ComPtr<IDWriteTextFormat> f; };
    std::vector<F> fmts_;
};

// Dessine l'accueil ; remplit les zones cliquables (en DIP).
void DrawHome(Ui& ui, ID2D1RenderTarget* rt, ID2D1Bitmap* logo, const HomeState& st, std::vector<Hit>& hits,
              float w, float h);
