#include "ui.h"

#include "prefs.h"

bool Ui::init(ID2D1Factory1* f, IDWriteFactory* w) {
    d2d = f;
    dw = w;
    // Icônes : Segoe Fluent Icons (Windows 11), sinon Segoe MDL2 Assets (Windows 10)
    ComPtr<IDWriteFontCollection> sys;
    dw->GetSystemFontCollection(&sys);
    UINT32 idx;
    BOOL exists = FALSE;
    sys->FindFamilyName(L"Segoe Fluent Icons", &idx, &exists);
    iconFont = exists ? L"Segoe Fluent Icons" : L"Segoe MDL2 Assets";
    return true;
}

IDWriteTextFormat* Ui::fmt(float size, DWRITE_FONT_WEIGHT w, bool icons) {
    for (auto& f : fmts_) if (f.size == size && f.w == w && f.icons == icons) return f.f.Get();
    F n{ size, w, icons };
    // Segoe UI Variable (Windows 11) ; DirectWrite retombe sur Segoe UI sinon.
    dw->CreateTextFormat(icons ? iconFont.c_str() : (size >= 20 ? L"Segoe UI Variable Display" : L"Segoe UI Variable Text"),
                         nullptr, w, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, size, L"fr-fr", &n.f);
    n.f->SetWordWrapping(DWRITE_WORD_WRAPPING_WRAP);
    n.f->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_NEAR);
    fmts_.push_back(n);
    return fmts_.back().f.Get();
}

void Ui::text(ID2D1RenderTarget* rt, const std::wstring& s, float size, DWRITE_FONT_WEIGHT w, D2D1_COLOR_F c,
              D2D1_RECT_F box, DWRITE_TEXT_ALIGNMENT align, bool icons) {
    auto* f = fmt(size, w, icons);
    f->SetTextAlignment(align);
    ComPtr<ID2D1SolidColorBrush> b;
    rt->CreateSolidColorBrush(c, &b);
    rt->DrawTextW(s.c_str(), (UINT32)s.size(), f, box, b.Get(), D2D1_DRAW_TEXT_OPTIONS_CLIP);
}

static void Round(ID2D1RenderTarget* rt, D2D1_RECT_F r, float radius, D2D1_COLOR_F fill, D2D1_COLOR_F stroke = { 0, 0, 0, 0 }) {
    ComPtr<ID2D1SolidColorBrush> b;
    rt->CreateSolidColorBrush(fill, &b);
    D2D1_ROUNDED_RECT rr{ r, radius, radius };
    rt->FillRoundedRectangle(rr, b.Get());
    if (stroke.a > 0) {
        b->SetColor(stroke);
        rt->DrawRoundedRectangle(rr, b.Get(), 1);
    }
}

// Contrôle segmenté (60 / 90 / 120 / 144…)
static void Segmented(Ui& ui, ID2D1RenderTarget* rt, float x, float y, const std::vector<std::wstring>& labels, int sel,
                      int idBase, int hover, std::vector<Hit>& hits) {
    float h = 30, pad = 3;
    std::vector<float> widths;
    float total = pad * 2;
    for (auto& l : labels) { float w = 22 + 7.2f * l.size(); widths.push_back(w); total += w; }
    Round(rt, { x, y, x + total, y + h }, 9, { 1, 1, 1, 0.07f }, Palette::line);
    float cx = x + pad;
    for (size_t i = 0; i < labels.size(); i++) {
        D2D1_RECT_F r{ cx, y + pad, cx + widths[i], y + h - pad };
        if ((int)i == sel) Round(rt, r, 7, { Palette::lilac.r, Palette::lilac.g, Palette::lilac.b, 0.9f });
        else if (hover == idBase + (int)i) Round(rt, r, 7, { 1, 1, 1, 0.08f });
        ui.text(rt, labels[i], 12.5f, (int)i == sel ? DWRITE_FONT_WEIGHT_SEMI_BOLD : DWRITE_FONT_WEIGHT_NORMAL,
                (int)i == sel ? Palette::night : Palette::text, { r.left, r.top + 4.5f, r.right, r.bottom },
                DWRITE_TEXT_ALIGNMENT_CENTER);
        hits.push_back({ r, idBase + (int)i });
        cx += widths[i];
    }
}

static void Toggle(ID2D1RenderTarget* rt, float x, float y, bool on, int id, std::vector<Hit>& hits) {
    D2D1_RECT_F r{ x, y, x + 44, y + 24 };
    Round(rt, r, 12, on ? Palette::lilac : D2D1_COLOR_F{ 1, 1, 1, 0.12f }, Palette::line);
    float cx = on ? r.right - 12 : r.left + 12;
    ComPtr<ID2D1SolidColorBrush> b;
    rt->CreateSolidColorBrush(on ? Palette::night : Palette::text, &b);
    rt->FillEllipse({ { cx, y + 12 }, 8.5f, 8.5f }, b.Get());
    hits.push_back({ r, id });
}

void DrawHome(Ui& ui, ID2D1RenderTarget* rt, ID2D1Bitmap* logo, const HomeState& st, std::vector<Hit>& hits,
              float Wd, float H) {
    hits.clear();
    // Fond : nuit MirAi en dégradé, lueur lilas en bas à droite
    ComPtr<ID2D1GradientStopCollection> stops;
    D2D1_GRADIENT_STOP gs[3] = { { 0, Palette::night }, { 0.55f, Palette::abyss }, { 1, Palette::night } };
    rt->CreateGradientStopCollection(gs, 3, &stops);
    ComPtr<ID2D1LinearGradientBrush> bg;
    rt->CreateLinearGradientBrush({ { 0, 0 }, { Wd, H } }, stops.Get(), &bg);
    rt->FillRectangle({ 0, 0, Wd, H }, bg.Get());
    ComPtr<ID2D1GradientStopCollection> gstops;
    D2D1_GRADIENT_STOP gg[2] = { { 0, { Palette::lilac.r, Palette::lilac.g, Palette::lilac.b, 0.22f } }, { 1, { 0, 0, 0, 0 } } };
    rt->CreateGradientStopCollection(gg, 2, &gstops);
    ComPtr<ID2D1RadialGradientBrush> glow;
    rt->CreateRadialGradientBrush({ { Wd * 0.85f, H * 0.82f }, { 0, 0 }, 340, 300 }, gstops.Get(), &glow);
    rt->FillRectangle({ 0, 0, Wd, H }, glow.Get());

    const float L = 40, R = Wd - 40;
    float y = 34;
    // En-tête
    if (logo) rt->DrawBitmap(logo, { L, y, L + 48, y + 48 });
    ui.text(rt, L"MirAi Station", 26, DWRITE_FONT_WEIGHT_SEMI_BOLD, Palette::text, { L + 64, y - 2, R, y + 34 });
    ui.text(rt, L"Votre téléphone devient un ordinateur. Tout passe en direct, sans internet.", 13,
            DWRITE_FONT_WEIGHT_NORMAL, Palette::muted, { L + 64, y + 32, R, y + 52 });
    y += 84;

    // Téléphones
    ui.text(rt, L"Téléphones", 12, DWRITE_FONT_WEIGHT_SEMI_BOLD, Palette::muted, { L, y, R, y + 18 });
    {   // Lien « Associer un téléphone » (débogage sans fil, code à 6 chiffres)
        D2D1_RECT_F link{ R - 190, y - 4, R, y + 18 };
        ui.text(rt, L"+  Associer un téléphone", 12.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD,
                st.hover == kPair ? D2D1_COLOR_F{ 0.95f, 0.8f, 1, 1 } : Palette::lilac,
                { link.left, link.top + 4, link.right, link.bottom }, DWRITE_TEXT_ALIGNMENT_TRAILING);
        hits.push_back({ link, kPair });
    }
    y += 26;
    if (st.devices.empty()) {
        ui.text(rt, st.adbMissing ? L"adb introuvable. Installez les outils Android (platform-tools)."
                                  : L"Aucun téléphone trouvé. Branchez-le en USB, ou activez le débogage sans fil sur le même réseau que ce PC.",
                13, DWRITE_FONT_WEIGHT_NORMAL, Palette::muted, { L, y, R, y + 40 });
        y += 50;
    }
    for (size_t i = 0; i < st.devices.size(); i++) {
        auto& d = st.devices[i];
        D2D1_RECT_F r{ L, y, R, y + 62 };
        bool sel = (int)i == st.picked, hov = st.hover == kCard + (int)i;
        Round(rt, r, 14,
              sel ? D2D1_COLOR_F{ Palette::lilac.r, Palette::lilac.g, Palette::lilac.b, 0.16f }
                  : hov ? D2D1_COLOR_F{ 1, 1, 1, 0.09f } : Palette::card,
              sel ? D2D1_COLOR_F{ Palette::lilac.r, Palette::lilac.g, Palette::lilac.b, 0.7f } : Palette::line);
        ui.text(rt, L"", 22, DWRITE_FONT_WEIGHT_NORMAL, Palette::lilac, { L + 16, y + 18, L + 44, y + 48 },
                DWRITE_TEXT_ALIGNMENT_LEADING, true);
        ui.text(rt, W(d.name), 15, DWRITE_FONT_WEIGHT_SEMI_BOLD, Palette::text, { L + 54, y + 11, R - 50, y + 32 });
        std::wstring det;
        if (!d.android.empty()) det += L"Android " + W(d.android) + L"  ·  ";
        det += d.wireless() ? L"Wi‑Fi local" : L"Câble USB";
        det += L"  ·  écran " + std::to_wstring(d.refresh) + L" Hz";
        ui.text(rt, det, 12, DWRITE_FONT_WEIGHT_NORMAL, Palette::muted, { L + 54, y + 33, R - 50, y + 52 });
        ui.text(rt, d.wireless() ? L"" : L"", 16, DWRITE_FONT_WEIGHT_NORMAL, Palette::muted,
                { R - 40, y + 21, R - 14, y + 44 }, DWRITE_TEXT_ALIGNMENT_TRAILING, true);
        hits.push_back({ r, kCard + (int)i });
        y += 72;
    }
    y += 10;

    // Réglages
    ui.text(rt, L"Réglages", 12, DWRITE_FONT_WEIGHT_SEMI_BOLD, Palette::muted, { L, y, R, y + 18 });
    y += 28;
    const float CX = L + 230;
    auto row = [&](const wchar_t* label, const std::wstring& note) {
        ui.text(rt, label, 13, DWRITE_FONT_WEIGHT_MEDIUM, Palette::text, { L, y + 6, CX - 10, y + 26 });
        if (!note.empty()) ui.text(rt, note, 12, DWRITE_FONT_WEIGHT_NORMAL, Palette::muted, { CX, y + 34, R, y + 68 });
    };
    static const int fpsList[] = { 60, 90, 120, 144 };
    int fsel = 0;
    for (int i = 0; i < 4; i++) if (fpsList[i] == g_prefs.fps) fsel = i;
    std::wstring fnote = L"Images par seconde envoyées à ce PC.";
    if (st.picked >= 0 && st.picked < (int)st.devices.size()) {
        auto& d = st.devices[st.picked];
        fnote = g_prefs.fps > d.refresh
            ? W(d.name) + L" affiche jusqu'à " + std::to_wstring(d.refresh) + L" i/s : la Station s'y limitera."
            : W(d.name) + L" peut tenir " + std::to_wstring(g_prefs.fps) + L" i/s.";
    }
    row(L"Fluidité", fnote);
    Segmented(ui, rt, CX, y, { L"60", L"90", L"120", L"144" }, fsel, kFps, st.hover, hits);
    y += 60;
    row(L"Netteté", L"");
    Segmented(ui, rt, CX, y, { L"Économie", L"Net" }, g_prefs.quality, kQuality, st.hover, hits);
    y += 44;
    row(L"Rendu du téléphone", L"Le téléphone calcule moins de pixels, ce PC agrandit et affûte l'image.");
    int rsel = g_prefs.renderScale > 0.9f ? 0 : g_prefs.renderScale > 0.7f ? 1 : 2;
    Segmented(ui, rt, CX, y, { L"Natif", L"Équilibré", L"Performance" }, rsel, kRender, st.hover, hits);
    y += 74;
    row(L"Écran du téléphone éteint", L"Économise la batterie. Le téléphone reste verrouillé.");
    Toggle(rt, CX, y + 3, g_prefs.panelOff, kPanel, hits);
    y += 62;
    row(L"Boost Station", L"Le téléphone se bride un peu plus tard en chauffant, pendant la Station seulement.");
    Toggle(rt, CX, y + 3, g_prefs.boost, kBoost, hits);

    // Pied : message + bouton
    float by = H - 64;
    if (!st.message.empty())
        ui.text(rt, st.message, 12, DWRITE_FONT_WEIGHT_MEDIUM, Palette::lilac, { L, by + 4, R - 190, by + 40 });
    bool can = st.picked >= 0;
    D2D1_RECT_F btn{ R - 160, by, R, by + 40 };
    Round(rt, btn, 10, can ? (st.hover == kConnect ? D2D1_COLOR_F{ 0.9f, 0.66f, 1, 1 } : Palette::lilac)
                           : D2D1_COLOR_F{ 1, 1, 1, 0.1f });
    ui.text(rt, L"Se connecter", 14, DWRITE_FONT_WEIGHT_SEMI_BOLD, can ? Palette::night : Palette::muted,
            { btn.left, btn.top + 10, btn.right, btn.bottom }, DWRITE_TEXT_ALIGNMENT_CENTER);
    if (can) hits.push_back({ btn, kConnect });
}
