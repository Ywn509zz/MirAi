// MirAi Station pour Windows — fenêtres, souris, clavier, plein écran, mode test.
#include "pair.h"
#include "session.h"
#include "ui.h"

#include <dwmapi.h>
#include <shellscalingapi.h>
#include <wincodec.h>
#include <windowsx.h>
#include <timeapi.h>

#include <algorithm>
#include <memory>

#pragma comment(lib, "dwmapi.lib")
#pragma comment(lib, "user32.lib")
#pragma comment(lib, "gdi32.lib")
#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "shell32.lib")

#define WM_HOME_DEVICES (WM_APP + 10)   // lParam : std::vector<Device>*
#define TIMER_REFRESH 1
#define TIMER_RESIZE  2
#define TIMER_STATS   3
#define TIMER_TEST    4

static HINSTANCE g_inst;
static Adb g_adb;
static Renderer g_renderer;
static Ui g_ui;
static std::unique_ptr<Session> g_session;
static HWND g_home = nullptr, g_station = nullptr;
static HomeState g_homeState;
static std::vector<Hit> g_hits;
static ComPtr<ID2D1HwndRenderTarget> g_homeRt;
static ComPtr<ID2D1Bitmap> g_logo;
static std::atomic<bool> g_refreshing{ false };

// Session
static int g_buttons = 0;
static bool g_fullscreen = false;
static WINDOWPLACEMENT g_place{ sizeof g_place };
static DWORD g_clipSeq = 0;
static std::wstring g_stats;
static bool g_stripHover = false;
static int g_stripHot = -1;
static std::vector<Hit> g_stripHits;
static int g_testStep = 0;

static float DpiScale(HWND h) { return GetDpiForWindow(h) / 96.f; }

static void DarkTitle(HWND h) {
    BOOL dark = TRUE;
    DwmSetWindowAttribute(h, 20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, &dark, sizeof dark);
}

// ---------------------------------------------------------------- logo (WIC → Direct2D)

static void LoadLogo(ID2D1RenderTarget* rt) {
    g_logo.Reset();
    ComPtr<IWICImagingFactory> wic;
    if (FAILED(CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&wic)))) return;
    ComPtr<IWICBitmapDecoder> dec;
    if (FAILED(wic->CreateDecoderFromFilename((ExeDir() + L"\\logo.png").c_str(), nullptr, GENERIC_READ,
                                              WICDecodeMetadataCacheOnLoad, &dec))) return;
    ComPtr<IWICBitmapFrameDecode> fr;
    dec->GetFrame(0, &fr);
    ComPtr<IWICFormatConverter> conv;
    wic->CreateFormatConverter(&conv);
    conv->Initialize(fr.Get(), GUID_WICPixelFormat32bppPBGRA, WICBitmapDitherTypeNone, nullptr, 0, WICBitmapPaletteTypeCustom);
    rt->CreateBitmapFromWicBitmap(conv.Get(), &g_logo);
}

// ---------------------------------------------------------------- accueil

static void RefreshDevices() {
    if (g_refreshing.exchange(true)) return;
    std::thread([] {
        auto* list = new std::vector<Device>(g_adb.path.empty() ? std::vector<Device>{} : g_adb.devices());
        if (!PostMessageW(g_home, WM_HOME_DEVICES, 0, (LPARAM)list)) delete list;
        g_refreshing = false;
    }).detach();
}

static void ShowHome(const std::wstring& message) {
    g_homeState.message = message;
    ShowWindow(g_home, SW_SHOW);
    SetForegroundWindow(g_home);
    RefreshDevices();
    SetTimer(g_home, TIMER_REFRESH, 2500, nullptr);
    InvalidateRect(g_home, nullptr, FALSE);
}

static void OpenSession(const Device& d);

static void Connect() {
    auto& st = g_homeState;
    if (st.picked < 0 || st.picked >= (int)st.devices.size()) return;
    g_prefs.lastDevice = st.devices[st.picked].model;
    g_prefs.save();
    KillTimer(g_home, TIMER_REFRESH);
    ShowWindow(g_home, SW_HIDE);
    OpenSession(st.devices[st.picked]);
}

static void HomeClick(int id, bool dbl) {
    auto& st = g_homeState;
    if (id >= kCard && id < kCard + 100) {
        st.picked = id - kCard;
        if (dbl) Connect();
    } else if (id >= kFps && id < kFps + 4) {
        static const int f[] = { 60, 90, 120, 144 };
        g_prefs.fps = f[id - kFps];
    } else if (id >= kQuality && id < kQuality + 2) {
        g_prefs.quality = id - kQuality;
    } else if (id >= kRender && id < kRender + 3) {
        static const float r[] = { 1.f, 0.75f, 0.6f };
        g_prefs.renderScale = r[id - kRender];
    } else if (id == kPanel) {
        g_prefs.panelOff = !g_prefs.panelOff;
    } else if (id == kBoost) {
        g_prefs.boost = !g_prefs.boost;
    } else if (id == kPair) {
        ShowPairWindow(g_inst, g_home, g_adb);
        return;
    } else if (id == kConnect) {
        Connect();
        return;
    }
    g_prefs.save();
    InvalidateRect(g_home, nullptr, FALSE);
}

static int HitAt(const std::vector<Hit>& hits, float x, float y) {
    for (auto& h : hits)
        if (x >= h.r.left && x <= h.r.right && y >= h.r.top && y <= h.r.bottom) return h.id;
    return -1;
}

// Mode test : dessine l'accueil dans une image (sans écran) et l'enregistre en PNG.
static void SaveHomePng(const std::wstring& path) {
    const float scale = 1.25f, w = 640, h = 780;
    ComPtr<IWICImagingFactory> wic;
    CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&wic));
    ComPtr<IWICBitmap> bmp;
    wic->CreateBitmap((UINT)(w * scale), (UINT)(h * scale), GUID_WICPixelFormat32bppPBGRA, WICBitmapCacheOnLoad, &bmp);
    ComPtr<ID2D1RenderTarget> rt;
    g_ui.d2d->CreateWicBitmapRenderTarget(bmp.Get(), D2D1::RenderTargetProperties(D2D1_RENDER_TARGET_TYPE_DEFAULT,
        D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED), 96 * scale, 96 * scale), &rt);
    if (!rt) return;
    LoadLogo(rt.Get());
    std::vector<Hit> hits;
    rt->BeginDraw();
    DrawHome(g_ui, rt.Get(), g_logo.Get(), g_homeState, hits, w, h);
    rt->EndDraw();
    g_logo.Reset();
    ComPtr<IWICStream> s;
    ComPtr<IWICBitmapEncoder> enc;
    ComPtr<IWICBitmapFrameEncode> fr;
    if (SUCCEEDED(wic->CreateStream(&s)) && SUCCEEDED(s->InitializeFromFilename(path.c_str(), GENERIC_WRITE)) &&
        SUCCEEDED(wic->CreateEncoder(GUID_ContainerFormatPng, nullptr, &enc))) {
        enc->Initialize(s.Get(), WICBitmapEncoderNoCache);
        enc->CreateNewFrame(&fr, nullptr);
        fr->Initialize(nullptr);
        fr->WriteSource(bmp.Get(), nullptr);
        fr->Commit();
        enc->Commit();
        Log("capture %s", U8(path).c_str());
    }
}

static LRESULT CALLBACK HomeProc(HWND h, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
    case WM_PAINT: {
        PAINTSTRUCT ps;
        BeginPaint(h, &ps);
        RECT r;
        GetClientRect(h, &r);
        if (!g_homeRt) {
            g_ui.d2d->CreateHwndRenderTarget(D2D1::RenderTargetProperties(D2D1_RENDER_TARGET_TYPE_DEFAULT,
                D2D1::PixelFormat(DXGI_FORMAT_UNKNOWN, D2D1_ALPHA_MODE_PREMULTIPLIED), 96 * DpiScale(h), 96 * DpiScale(h)),
                D2D1::HwndRenderTargetProperties(h, D2D1::SizeU(r.right, r.bottom)), &g_homeRt);
            g_homeRt->SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
            LoadLogo(g_homeRt.Get());
        }
        g_homeRt->BeginDraw();
        float s = DpiScale(h);
        DrawHome(g_ui, g_homeRt.Get(), g_logo.Get(), g_homeState, g_hits, r.right / s, r.bottom / s);
        if (g_homeRt->EndDraw() == D2DERR_RECREATE_TARGET) g_homeRt.Reset();
        EndPaint(h, &ps);
        return 0;
    }
    case WM_SIZE:
        if (g_homeRt) g_homeRt->Resize(D2D1::SizeU(LOWORD(lp), HIWORD(lp)));
        InvalidateRect(h, nullptr, FALSE);
        return 0;
    case WM_DPICHANGED: {
        g_homeRt.Reset();
        auto* r = (RECT*)lp;
        SetWindowPos(h, nullptr, r->left, r->top, r->right - r->left, r->bottom - r->top, SWP_NOZORDER);
        return 0;
    }
    case WM_MOUSEMOVE: {
        float s = DpiScale(h);
        int id = HitAt(g_hits, GET_X_LPARAM(lp) / s, GET_Y_LPARAM(lp) / s);
        if (id != g_homeState.hover) { g_homeState.hover = id; InvalidateRect(h, nullptr, FALSE); }
        SetCursor(LoadCursor(nullptr, id >= 0 ? IDC_HAND : IDC_ARROW));
        TRACKMOUSEEVENT t{ sizeof t, TME_LEAVE, h };
        TrackMouseEvent(&t);
        return 0;
    }
    case WM_MOUSELEAVE:
        g_homeState.hover = -1;
        InvalidateRect(h, nullptr, FALSE);
        return 0;
    case WM_LBUTTONDOWN:
    case WM_LBUTTONDBLCLK: {
        float s = DpiScale(h);
        int id = HitAt(g_hits, GET_X_LPARAM(lp) / s, GET_Y_LPARAM(lp) / s);
        if (id >= 0) HomeClick(id, msg == WM_LBUTTONDBLCLK);
        return 0;
    }
    case WM_KEYDOWN:
        if (wp == VK_RETURN) Connect();
        return 0;
    case WM_TIMER:
        if (wp == TIMER_REFRESH) RefreshDevices();
        if (wp == 99) {
            KillTimer(h, 99);
            std::wstring dir = g_homeState.message.substr(8);
            g_homeState.message.clear();
            SaveHomePng(dir + L"\\home.png");
            PostQuitMessage(0);
        }
        return 0;
    case WM_HOME_DEVICES: {
        std::unique_ptr<std::vector<Device>> list((std::vector<Device>*)lp);
        auto& st = g_homeState;
        std::string keep = (st.picked >= 0 && st.picked < (int)st.devices.size()) ? st.devices[st.picked].serial : "";
        st.devices = *list;
        st.adbMissing = g_adb.path.empty();
        st.picked = -1;
        for (size_t i = 0; i < st.devices.size(); i++) if (st.devices[i].serial == keep) st.picked = (int)i;
        if (st.picked < 0)
            for (size_t i = 0; i < st.devices.size(); i++) if (st.devices[i].model == g_prefs.lastDevice) st.picked = (int)i;
        if (st.picked < 0 && !st.devices.empty()) st.picked = 0;
        InvalidateRect(h, nullptr, FALSE);
        return 0;
    }
    case WM_PAIR_DONE:
        RefreshDevices();
        return 0;
    case WM_CLOSE:
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(h, msg, wp, lp);
}

// ---------------------------------------------------------------- session

// Taille rendue par le téléphone : fenêtre × « Rendu » (ce PC agrandit le reste).
static void WantedSize(int& w, int& h, int& dpi) {
    RECT r;
    GetClientRect(g_station, &r);
    float s = DpiScale(g_station);
    float pw = std::max(640L, r.right) * g_prefs.renderScale, ph = std::max(400L, r.bottom) * g_prefs.renderScale;
    float cap = g_prefs.maxWidth();
    if (pw > cap) { ph = ph * cap / pw; pw = cap; }
    w = (int)pw & ~7;
    h = (int)ph & ~7;
    dpi = (int)std::lround(160.f * pw / (std::max(640L, r.right) / s));
}

static void SetFullscreen(bool on) {
    if (on == g_fullscreen) return;
    g_fullscreen = on;
    DWORD style = GetWindowLongW(g_station, GWL_STYLE);
    if (on) {
        GetWindowPlacement(g_station, &g_place);
        MONITORINFO mi{ sizeof mi };
        GetMonitorInfoW(MonitorFromWindow(g_station, MONITOR_DEFAULTTONEAREST), &mi);
        SetWindowLongW(g_station, GWL_STYLE, (style & ~WS_OVERLAPPEDWINDOW) | WS_POPUP);
        SetWindowPos(g_station, HWND_TOP, mi.rcMonitor.left, mi.rcMonitor.top, mi.rcMonitor.right - mi.rcMonitor.left,
                     mi.rcMonitor.bottom - mi.rcMonitor.top, SWP_FRAMECHANGED | SWP_NOOWNERZORDER);
    } else {
        SetWindowLongW(g_station, GWL_STYLE, (style & ~WS_POPUP) | WS_OVERLAPPEDWINDOW);
        SetWindowPlacement(g_station, &g_place);
        SetWindowPos(g_station, nullptr, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_FRAMECHANGED);
    }
    g_prefs.fullscreen = on;
    g_prefs.save();
}

// Barre de session (en haut, visible quand la souris s'en approche) + statistiques
static void DrawOverlay(ID2D1DeviceContext* dc, float Wd, float H, float s) {
    g_stripHits.clear();
    auto brush = [&](D2D1_COLOR_F c) { ComPtr<ID2D1SolidColorBrush> b; dc->CreateSolidColorBrush(c, &b); return b; };
    dc->SetTransform(D2D1::Matrix3x2F::Scale(s, s));
    float w = Wd / s;
    if (g_stripHover && g_session) {
        D2D1_RECT_F bar{ w / 2 - 300, 10, w / 2 + 300, 50 };
        dc->FillRoundedRectangle({ bar, 14, 14 }, brush({ 0.07f, 0.06f, 0.19f, 0.86f }).Get());
        dc->DrawRoundedRectangle({ bar, 14, 14 }, brush(Palette::line).Get(), 1);
        const wchar_t* rname = g_prefs.renderScale > 0.9f ? L"Natif" : g_prefs.renderScale > 0.7f ? L"Équilibré" : L"Performance";
        std::wstring items[4] = { W(g_session->device().name) + L"  ▾", std::wstring(L"Rendu : ") + rname + L"  ▾",
                                  g_fullscreen ? L"Quitter le plein écran" : L"Plein écran", L"Accueil" };
        float x = bar.left + 10;
        float widths[4] = { 160, 170, 150, 90 };
        for (int i = 0; i < 4; i++) {
            D2D1_RECT_F r{ x, bar.top + 6, x + widths[i] - 8, bar.bottom - 6 };
            if (g_stripHot == i) dc->FillRoundedRectangle({ r, 9, 9 }, brush({ 1, 1, 1, 0.1f }).Get());
            g_ui.text(dc, items[i], 13, DWRITE_FONT_WEIGHT_MEDIUM, i == 0 ? Palette::lilac : Palette::text,
                      { r.left, r.top + 6, r.right, r.bottom }, DWRITE_TEXT_ALIGNMENT_CENTER);
            g_stripHits.push_back({ { r.left * s, r.top * s, r.right * s, r.bottom * s }, i });
            x += widths[i];
        }
    }
    if (g_prefs.showStats && !g_stats.empty()) {
        D2D1_RECT_F r{ w - 420, H / s - 40, w - 12, H / s - 12 };
        dc->FillRoundedRectangle({ r, 8, 8 }, brush({ 0.07f, 0.06f, 0.19f, 0.78f }).Get());
        g_ui.text(dc, g_stats, 11.5f, DWRITE_FONT_WEIGHT_MEDIUM, Palette::text, { r.left, r.top + 6, r.right, r.bottom },
                  DWRITE_TEXT_ALIGNMENT_CENTER);
    }
    dc->SetTransform(D2D1::Matrix3x2F::Identity());
}

static void CloseSession(const std::wstring& reason) {
    if (g_session) { g_session->stop(); g_session.reset(); }
    g_renderer.setOverlay(nullptr);
    g_renderer.detach();
    if (g_station) { DestroyWindow(g_station); g_station = nullptr; }
    g_fullscreen = false;
    ShowHome(reason);
}

static void OpenSession(const Device& d) {
    g_station = CreateWindowExW(0, L"MirAiStation", (L"MirAi Station · " + W(d.name)).c_str(), WS_OVERLAPPEDWINDOW,
                                CW_USEDEFAULT, CW_USEDEFAULT, (int)(1280 * DpiScale(g_home)), (int)(780 * DpiScale(g_home)),
                                nullptr, nullptr, g_inst, nullptr);
    DarkTitle(g_station);
    ShowWindow(g_station, SW_SHOW);
    if (g_prefs.fullscreen) SetFullscreen(true);
    g_renderer.setDpiScale(DpiScale(g_station));
    g_renderer.attach(g_station);
    g_renderer.setOverlay(DrawOverlay);
    int w, h, dpi;
    WantedSize(w, h, dpi);
    // Fréquence de l'écran : inutile d'envoyer plus, et le téléphone s'y cale.
    int hz = (int)std::lround(g_renderer.refreshHz());
    int fps = std::min(g_prefs.fps, hz);
    g_session = std::make_unique<Session>(g_adb, d, g_renderer, g_station);
    g_session->start(w, h, dpi, fps, hz);
    SetTimer(g_station, TIMER_STATS, 1000, nullptr);
    if (TestMode()) SetTimer(g_station, TIMER_TEST, 1000, nullptr);
}

static bool DeviceXY(LPARAM lp, int& x, int& y) {
    if (!g_session || !g_session->videoW()) return false;
    float vx, vy, vw, vh;
    g_renderer.videoRect(vx, vy, vw, vh);
    if (vw <= 0) return false;
    float mx = (float)GET_X_LPARAM(lp), my = (float)GET_Y_LPARAM(lp);
    x = (int)std::clamp((mx - vx) / vw * g_session->videoW(), 0.f, (float)g_session->videoW() - 1);
    y = (int)std::clamp((my - vy) / vh * g_session->videoH(), 0.f, (float)g_session->videoH() - 1);
    return true;
}

static int Meta() {
    int m = 0;
    if (GetKeyState(VK_SHIFT) & 0x8000) m |= 0x41;                  // SHIFT_ON | SHIFT_LEFT_ON
    bool altgr = (GetKeyState(VK_RMENU) & 0x8000) != 0;
    if ((GetKeyState(VK_MENU) & 0x8000) && !altgr) m |= 0x12;       // ALT_ON | ALT_LEFT_ON
    if ((GetKeyState(VK_CONTROL) & 0x8000) && !altgr) m |= 0x3000;  // CTRL_ON | CTRL_LEFT_ON
    return m;
}

static int AndroidKey(WPARAM vk) {
    switch (vk) {
    case VK_RETURN: return 66;  case VK_BACK: return 67;   case VK_DELETE: return 112;
    case VK_TAB: return 61;     case VK_ESCAPE: return 4;  // Échap → Retour
    case VK_LEFT: return 21;    case VK_RIGHT: return 22;  case VK_DOWN: return 20;  case VK_UP: return 19;
    case VK_HOME: return 122;   case VK_END: return 123;   case VK_PRIOR: return 92; case VK_NEXT: return 93;
    }
    return 0;
}

static void PushClipboardIfChanged() {
    DWORD seq = GetClipboardSequenceNumber();
    if (seq == g_clipSeq || !g_session) return;
    g_clipSeq = seq;
    if (!OpenClipboard(g_station)) return;
    if (HANDLE hd = GetClipboardData(CF_UNICODETEXT)) {
        if (auto* p = (const wchar_t*)GlobalLock(hd)) { g_session->pushClipboard(U8(p)); GlobalUnlock(hd); }
    }
    CloseClipboard();
}

static void StripMenu(int item) {
    if (item == 2) { SetFullscreen(!g_fullscreen); return; }
    if (item == 3) { CloseSession(L""); return; }
    HMENU m = CreatePopupMenu();
    std::vector<Device> list;
    if (item == 0) {
        list = g_adb.devices();
        for (size_t i = 0; i < list.size(); i++)
            AppendMenuW(m, MF_STRING | (list[i].serial == g_session->device().serial ? MF_CHECKED : 0), 1 + i, W(list[i].name).c_str());
    } else {
        const wchar_t* names[3] = { L"Natif (100 %)", L"Équilibré (75 %)", L"Performance (60 %)" };
        float vals[3] = { 1.f, 0.75f, 0.6f };
        for (int i = 0; i < 3; i++)
            AppendMenuW(m, MF_STRING | (std::fabs(vals[i] - g_prefs.renderScale) < 0.01f ? MF_CHECKED : 0), 100 + i, names[i]);
    }
    POINT pt;
    GetCursorPos(&pt);
    int cmd = TrackPopupMenu(m, TPM_RETURNCMD | TPM_NONOTIFY, pt.x, pt.y, 0, g_station, nullptr);
    DestroyMenu(m);
    if (cmd >= 1 && cmd <= (int)list.size()) {
        Device d = list[cmd - 1];
        if (d.serial == g_session->device().serial) return;
        CloseSession(L"");
        KillTimer(g_home, TIMER_REFRESH);
        ShowWindow(g_home, SW_HIDE);
        OpenSession(d);
    } else if (cmd >= 100) {
        float vals[3] = { 1.f, 0.75f, 0.6f };
        g_prefs.renderScale = vals[cmd - 100];
        g_prefs.save();
        int w, h, dpi;
        WantedSize(w, h, dpi);
        g_session->resize(w, h, dpi);
    }
}

static LRESULT CALLBACK StationProc(HWND h, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
    case WM_SIZE:
        g_renderer.resized();
        SetTimer(h, TIMER_RESIZE, 400, nullptr);
        return 0;
    case WM_TIMER:
        if (wp == TIMER_RESIZE) {
            KillTimer(h, TIMER_RESIZE);
            if (g_session) { int w, hh, dpi; WantedSize(w, hh, dpi); g_session->resize(w, hh, dpi); }
        } else if (wp == TIMER_STATS && g_session) {
            int f = g_session->takeFrames();
            double mbps = g_session->takeBytes() * 8 / 1e6;
            wchar_t b[200];
            swprintf_s(b, L"%d i/s reçues · %d affichées · %.1f Mb/s · tampon %.0f ms · %s · écran %.0f Hz", f,
                       g_renderer.shownPerSecond(), mbps, g_renderer.bufferDelay() * 1000,
                       g_session->direct() ? L"Wi‑Fi direct" : L"adb", g_renderer.refreshHz());
            g_stats = b;
            if (TestMode()) Log("stats : %s", U8(g_stats).c_str());
            if (g_prefs.showStats) g_renderer.invalidate();
        } else if (wp == TIMER_TEST && g_session) {
            // Mode test : défilement automatique et captures
            g_testStep++;
            wchar_t dir[MAX_PATH];
            GetEnvironmentVariableW(L"STATION_SNAP", dir, MAX_PATH);
            if (g_testStep == 6 && dir[0]) g_renderer.snapshot(std::wstring(dir) + L"\\station.png");
            if (g_testStep >= 7 && g_testStep < 40) {
                int vw = g_session->videoW(), vh = g_session->videoH();
                for (int i = 0; i < 70; i++) { g_session->scroll(vw / 2, vh / 2, 0, (g_testStep % 4 < 2 ? -0.6f : 0.6f)); Sleep(12); }
            }
            if (g_testStep == 20 && dir[0]) g_renderer.snapshot(std::wstring(dir) + L"\\station2.png");
            if (g_testStep >= 42) PostQuitMessage(0);
        }
        return 0;
    case WM_MOUSEMOVE: {
        int y = GET_Y_LPARAM(lp);
        bool nearTop = y < (int)(60 * DpiScale(h));
        int hot = nearTop ? HitAt(g_stripHits, (float)GET_X_LPARAM(lp), (float)y) : -1;
        if (nearTop != g_stripHover || hot != g_stripHot) { g_stripHover = nearTop; g_stripHot = hot; g_renderer.invalidate(); }
        int x, yy;
        if (hot < 0 && DeviceXY(lp, x, yy) && g_session) g_session->mouse(2, x, yy, g_buttons);
        TRACKMOUSEEVENT t{ sizeof t, TME_LEAVE, h };
        TrackMouseEvent(&t);
        return 0;
    }
    case WM_MOUSELEAVE:
        if (g_stripHover) { g_stripHover = false; g_renderer.invalidate(); }
        return 0;
    case WM_LBUTTONDOWN: case WM_RBUTTONDOWN: case WM_MBUTTONDOWN: {
        if (msg == WM_LBUTTONDOWN && g_stripHot >= 0) { StripMenu(g_stripHot); return 0; }
        int b = msg == WM_LBUTTONDOWN ? 1 : msg == WM_RBUTTONDOWN ? 2 : 4;
        int x, y;
        if (!DeviceXY(lp, x, y)) return 0;
        SetCapture(h);
        g_buttons |= b;
        g_session->mouse(0, x, y, g_buttons);
        return 0;
    }
    case WM_LBUTTONUP: case WM_RBUTTONUP: case WM_MBUTTONUP: {
        int b = msg == WM_LBUTTONUP ? 1 : msg == WM_RBUTTONUP ? 2 : 4;
        if (!(g_buttons & b)) return 0;
        g_buttons &= ~b;
        if (!g_buttons) ReleaseCapture();
        int x, y;
        if (DeviceXY(lp, x, y)) g_session->mouse(1, x, y, g_buttons);
        return 0;
    }
    case WM_MOUSEWHEEL: case WM_MOUSEHWHEEL: {
        if (!g_session) return 0;
        POINT pt{ GET_X_LPARAM(lp), GET_Y_LPARAM(lp) };
        ScreenToClient(h, &pt);
        int x, y;
        if (!DeviceXY(MAKELPARAM(pt.x, pt.y), x, y)) return 0;
        float v = GET_WHEEL_DELTA_WPARAM(wp) / 120.f;
        if (msg == WM_MOUSEWHEEL) g_session->scroll(x, y, 0, v); else g_session->scroll(x, y, v, 0);
        return 0;
    }
    case WM_KEYDOWN: case WM_SYSKEYDOWN: case WM_KEYUP: case WM_SYSKEYUP: {
        bool down = msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN;
        if (down && wp == VK_F11) { SetFullscreen(!g_fullscreen); return 0; }
        if (down && wp == VK_F9) { g_prefs.showStats = !g_prefs.showStats; g_prefs.save(); g_renderer.invalidate(); return 0; }
        if (!g_session) return 0;
        int meta = Meta();
        if (int code = AndroidKey(wp)) { g_session->key(down ? 0 : 1, code, meta); return 0; }
        // Raccourcis Ctrl + lettre (Ctrl+C, Ctrl+V…) ; Ctrl+V envoie d'abord le presse-papiers du PC.
        if ((meta & 0x3000) && wp >= 'A' && wp <= 'Z') {
            if (down && wp == 'V') PushClipboardIfChanged();
            g_session->key(down ? 0 : 1, 29 + (int)(wp - 'A'), meta);
            return 0;
        }
        if (msg == WM_SYSKEYDOWN || msg == WM_SYSKEYUP) return DefWindowProcW(h, msg, wp, lp);
        return 0;
    }
    case WM_CHAR: {
        // Texte déjà composé par Windows (AZERTY, AltGr, touches mortes)
        if (!g_session) return 0;
        static wchar_t high = 0;
        wchar_t c = (wchar_t)wp;
        if (c >= 0xD800 && c <= 0xDBFF) { high = c; return 0; }
        if (c < 32 || c == 127) return 0;
        if ((Meta() & 0x3000)) return 0;
        std::wstring s;
        if (c >= 0xDC00 && c <= 0xDFFF && high) { s += high; high = 0; }
        s += c;
        g_session->text(U8(s));
        return 0;
    }
    case WM_ACTIVATE:
        if (LOWORD(wp) != WA_INACTIVE) PushClipboardIfChanged();
        return 0;
    case WM_STATION_CLIP: {
        std::unique_ptr<std::wstring> t((std::wstring*)lp);
        if (OpenClipboard(h)) {
            EmptyClipboard();
            size_t n = (t->size() + 1) * sizeof(wchar_t);
            HGLOBAL g = GlobalAlloc(GMEM_MOVEABLE, n);
            memcpy(GlobalLock(g), t->c_str(), n);
            GlobalUnlock(g);
            SetClipboardData(CF_UNICODETEXT, g);
            CloseClipboard();
            g_clipSeq = GetClipboardSequenceNumber();
        }
        return 0;
    }
    case WM_STATION_READY:
        Log("première image affichée");
        return 0;
    case WM_STATION_END: {
        std::unique_ptr<std::string> r((std::string*)lp);
        if (TestMode()) { Log("fin : %s", r->c_str()); PostQuitMessage(0); return 0; }
        CloseSession(W(*r));
        return 0;
    }
    case WM_CLOSE:
        if (TestMode()) { PostQuitMessage(0); return 0; }
        CloseSession(L"");
        return 0;
    }
    return DefWindowProcW(h, msg, wp, lp);
}

// ---------------------------------------------------------------- démarrage

int WINAPI wWinMain(HINSTANCE inst, HINSTANCE, LPWSTR, int) {
    g_inst = inst;
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    timeBeginPeriod(1);
    g_prefs.load();
    Log("MirAi Station démarre");
    if (!g_renderer.init()) {
        MessageBoxW(nullptr, L"Direct3D 11 est indisponible sur ce PC.", L"MirAi Station", MB_ICONERROR);
        return 1;
    }
    g_ui.init(g_renderer.d2d(), g_renderer.dwrite());
    if (!g_adb.init()) Log("adb introuvable");
    else Log("adb : %s", U8(g_adb.path).c_str());

    HICON icon = (HICON)LoadImageW(inst, MAKEINTRESOURCEW(1), IMAGE_ICON, 0, 0, LR_DEFAULTSIZE);
    WNDCLASSEXW wc{ sizeof wc };
    wc.style = CS_DBLCLKS;
    wc.lpfnWndProc = HomeProc;
    wc.hInstance = inst;
    wc.hCursor = LoadCursor(nullptr, IDC_ARROW);
    wc.hIcon = icon;
    wc.lpszClassName = L"MirAiHome";
    RegisterClassExW(&wc);
    wc.lpfnWndProc = StationProc;
    wc.lpszClassName = L"MirAiStation";
    wc.hbrBackground = nullptr;
    RegisterClassExW(&wc);

    g_home = CreateWindowExW(0, L"MirAiHome", L"MirAi Station", WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX,
                             CW_USEDEFAULT, CW_USEDEFAULT, 100, 100, nullptr, nullptr, inst, nullptr);
    float s = DpiScale(g_home);
    RECT r{ 0, 0, (LONG)(640 * s), (LONG)(780 * s) };
    AdjustWindowRectExForDpi(&r, WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX, FALSE, 0, GetDpiForWindow(g_home));
    SetWindowPos(g_home, nullptr, 0, 0, r.right - r.left, r.bottom - r.top, SWP_NOMOVE | SWP_NOZORDER);
    DarkTitle(g_home);

    // Mode test : ouvre directement le téléphone demandé
    wchar_t serial[256] = {};
    if (TestMode() && GetEnvironmentVariableW(L"STATION_SERIAL", serial, 256)) {
        // adb vient peut-être de démarrer : la découverte réseau prend quelques secondes.
        for (int attempt = 0; attempt < 10 && !g_session; attempt++) {
            for (auto& d : g_adb.devices())
                if (d.serial == U8(serial) || d.name == U8(serial) || d.model == U8(serial)) { OpenSession(d); break; }
            if (!g_session) Sleep(2000);
        }
        if (!g_session) { Log("téléphone %s introuvable", U8(serial).c_str()); return 2; }
    } else {
        ShowHome(L"");
        wchar_t dir[MAX_PATH];
        if (TestMode() && GetEnvironmentVariableW(L"STATION_SNAP", dir, MAX_PATH)) {
            // Laisser le temps de trouver les téléphones, puis capturer et quitter.
            SetTimer(g_home, 99, 5000, nullptr);
            g_homeState.message = std::wstring(L"__snap__") + dir;
        }
    }

    MSG m;
    while (GetMessageW(&m, nullptr, 0, 0)) {
        HWND pw = PairWindow();   // sans chercher parmi toutes les fenêtres à chaque message
        if (pw && IsDialogMessageW(pw, &m)) continue;   // Tab et Entrée dans la fenêtre d'association
        TranslateMessage(&m);
        DispatchMessageW(&m);
    }
    if (g_session) { g_session->stop(); g_session.reset(); }
    g_renderer.detach();
    timeEndPeriod(1);
    Log("MirAi Station s'arrête");
    return 0;
}
