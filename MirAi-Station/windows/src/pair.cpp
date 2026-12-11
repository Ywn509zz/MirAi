#include "pair.h"

#include "prefs.h"

#include <dwmapi.h>
#include <memory>

// Champs de la fenêtre
enum { IDC_ADDR = 10, IDC_CODE, IDC_CONN, IDC_GO, IDC_STATUS };

static HWND g_pair = nullptr, g_owner = nullptr;
static Adb* g_padb = nullptr;
static HBRUSH g_bg = nullptr, g_field = nullptr;
static HFONT g_font = nullptr, g_bold = nullptr;

static std::string Field(int id) {
    wchar_t b[128] = {};
    GetDlgItemTextW(g_pair, id, b, 128);
    std::wstring w(b);
    while (!w.empty() && iswspace(w.back())) w.pop_back();
    while (!w.empty() && iswspace(w.front())) w.erase(w.begin());
    return U8(w);
}

static void Status(const std::wstring& s) { SetDlgItemTextW(g_pair, IDC_STATUS, s.c_str()); }

HWND PairWindow() { return g_pair; }

// Associer, se connecter, puis passer le téléphone sur un port fixe (5555) pour qu'il se
// reconnecte tout seul même si le port du débogage sans fil change.
static void Pair(std::string addr, std::string code, std::string conn) {
    Adb& adb = *g_padb;
    auto out = adb.run({ "pair", addr, code }, 20000);
    if (out.find("Successfully paired") == std::string::npos) {
        auto* m = new std::wstring(L"Association refusée : vérifiez le code et l'adresse (ils changent à chaque ouverture).");
        PostMessageW(g_pair, WM_PAIR_DONE, 0, (LPARAM)m);
        return;
    }
    std::string ip = addr.substr(0, addr.find(':'));
    std::string target = conn;
    if (target.empty()) {
        // Sans adresse de connexion : la découverte réseau (si le pare-feu la laisse passer)
        for (int i = 0; i < 5 && target.empty(); i++) {
            Sleep(1500);
            for (auto& l : std::vector<std::string>{ adb.run({ "mdns", "services" }) }) {
                auto p = l.find(ip + ":");
                if (p != std::string::npos && l.find("_adb-tls-connect") != std::string::npos)
                    target = l.substr(p, l.find_first_of("\r\n", p) - p);
            }
        }
    }
    if (target.empty()) {
        auto* m = new std::wstring(L"Associé ! Indiquez maintenant l'« Adresse IP et port » affichée sur l'écran Débogage sans fil, puis réessayez.");
        PostMessageW(g_pair, WM_PAIR_DONE, 0, (LPARAM)m);
        return;
    }
    out = adb.run({ "connect", target }, 8000);
    if (out.find("connected to") == std::string::npos) {
        auto* m = new std::wstring(L"Associé, mais connexion impossible : " + W(out));
        PostMessageW(g_pair, WM_PAIR_DONE, 0, (LPARAM)m);
        return;
    }
    adb.run({ "-s", target, "tcpip", "5555" }, 8000);
    Sleep(3000);
    std::string fixed = ip + ":5555";
    out = adb.run({ "connect", fixed }, 8000);
    std::string keep = out.find("connected to") != std::string::npos ? fixed : target;
    if (g_prefs.knownAddrs.find(keep) == std::string::npos) {
        g_prefs.knownAddrs += (g_prefs.knownAddrs.empty() ? "" : ";") + keep;
        g_prefs.save();
    }
    PostMessageW(g_pair, WM_PAIR_DONE, 1, (LPARAM)new std::wstring(L"Téléphone associé et connecté (" + W(keep) + L")."));
}

static HWND Edit(HWND p, int id, int x, int y, int w, const wchar_t* cue, float s) {
    HWND e = CreateWindowExW(0, L"EDIT", L"", WS_CHILD | WS_VISIBLE | WS_TABSTOP | ES_AUTOHSCROLL,
                             (int)(x * s), (int)(y * s), (int)(w * s), (int)(28 * s), p, (HMENU)(INT_PTR)id, nullptr, nullptr);
    SendMessageW(e, WM_SETFONT, (WPARAM)g_font, TRUE);
    SendMessageW(e, EM_SETCUEBANNER, TRUE, (LPARAM)cue);
    return e;
}

static HWND Label(HWND p, int id, int x, int y, int w, int h, const wchar_t* t, float s, HFONT f) {
    HWND l = CreateWindowExW(0, L"STATIC", t, WS_CHILD | WS_VISIBLE, (int)(x * s), (int)(y * s), (int)(w * s), (int)(h * s),
                             p, (HMENU)(INT_PTR)id, nullptr, nullptr);
    SendMessageW(l, WM_SETFONT, (WPARAM)f, TRUE);
    return l;
}

static LRESULT CALLBACK PairProc(HWND h, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
    case WM_CTLCOLORSTATIC:
        SetTextColor((HDC)wp, GetDlgCtrlID((HWND)lp) == IDC_STATUS ? RGB(217, 140, 255) : RGB(232, 235, 255));
        SetBkColor((HDC)wp, RGB(8, 10, 40));
        return (LRESULT)g_bg;
    case WM_CTLCOLOREDIT:
        SetTextColor((HDC)wp, RGB(245, 246, 255));
        SetBkColor((HDC)wp, RGB(28, 30, 66));
        return (LRESULT)g_field;
    case WM_COMMAND:
        if (LOWORD(wp) == IDC_GO || (LOWORD(wp) == IDOK)) {
            std::string addr = Field(IDC_ADDR), code = Field(IDC_CODE), conn = Field(IDC_CONN);
            if (addr.find(':') == std::string::npos || code.size() < 6) {
                Status(L"Renseignez l'adresse (ex. 172.20.10.6:37145) et le code à 6 chiffres.");
                return 0;
            }
            EnableWindow(GetDlgItem(h, IDC_GO), FALSE);
            Status(L"Association en cours…");
            std::thread(Pair, addr, code, conn).detach();
        }
        return 0;
    case WM_PAIR_DONE: {
        std::unique_ptr<std::wstring> m((std::wstring*)lp);
        Status(*m);
        EnableWindow(GetDlgItem(h, IDC_GO), TRUE);
        if (wp == 1) PostMessageW(g_owner, WM_PAIR_DONE, 0, 0);
        return 0;
    }
    case WM_CLOSE:
        DestroyWindow(h);
        return 0;
    case WM_DESTROY:
        g_pair = nullptr;
        return 0;
    }
    return DefWindowProcW(h, msg, wp, lp);
}

void ShowPairWindow(HINSTANCE inst, HWND owner, Adb& adb) {
    if (g_pair) { SetForegroundWindow(g_pair); return; }
    g_owner = owner;
    g_padb = &adb;
    if (!g_bg) {
        g_bg = CreateSolidBrush(RGB(8, 10, 40));
        g_field = CreateSolidBrush(RGB(28, 30, 66));
        WNDCLASSEXW wc{ sizeof wc };
        wc.lpfnWndProc = PairProc;
        wc.hInstance = inst;
        wc.hCursor = LoadCursor(nullptr, IDC_ARROW);
        wc.hbrBackground = g_bg;
        wc.lpszClassName = L"MirAiPair";
        RegisterClassExW(&wc);
    }
    float s = GetDpiForWindow(owner) / 96.f;
    if (g_font) { DeleteObject(g_font); DeleteObject(g_bold); }
    g_font = CreateFontW(-(int)(13 * s), 0, 0, 0, FW_NORMAL, 0, 0, 0, DEFAULT_CHARSET, 0, 0, CLEARTYPE_QUALITY, 0, L"Segoe UI");
    g_bold = CreateFontW(-(int)(17 * s), 0, 0, 0, FW_SEMIBOLD, 0, 0, 0, DEFAULT_CHARSET, 0, 0, CLEARTYPE_QUALITY, 0, L"Segoe UI");
    RECT orc;
    GetWindowRect(owner, &orc);
    RECT r{ 0, 0, (LONG)(460 * s), (LONG)(400 * s) };
    AdjustWindowRectExForDpi(&r, WS_CAPTION | WS_SYSMENU, FALSE, 0, GetDpiForWindow(owner));
    g_pair = CreateWindowExW(0, L"MirAiPair", L"Associer un téléphone", WS_CAPTION | WS_SYSMENU | WS_VISIBLE,
                             orc.left + 60, orc.top + 80, r.right - r.left, r.bottom - r.top, owner, nullptr, inst, nullptr);
    BOOL dark = TRUE;
    DwmSetWindowAttribute(g_pair, 20, &dark, sizeof dark);
    HWND p = g_pair;
    Label(p, 0, 24, 18, 412, 24, L"Associer un téléphone en Wi‑Fi", s, g_bold);
    Label(p, 0, 24, 48, 412, 54,
          L"Sur le téléphone : Options pour les développeurs → Débogage sans fil → « Associer l'appareil avec un code d'association ».",
          s, g_font);
    Label(p, 0, 24, 112, 412, 18, L"Adresse IP et port d'association", s, g_font);
    Edit(p, IDC_ADDR, 24, 132, 412, L"ex. 172.20.10.6:37145", s);
    Label(p, 0, 24, 170, 412, 18, L"Code d'association (6 chiffres)", s, g_font);
    Edit(p, IDC_CODE, 24, 190, 180, L"123456", s);
    Label(p, 0, 24, 228, 412, 18, L"Adresse IP et port (écran Débogage sans fil, facultatif)", s, g_font);
    Edit(p, IDC_CONN, 24, 248, 412, L"ex. 172.20.10.6:41987", s);
    HWND go = CreateWindowExW(0, L"BUTTON", L"Associer", WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_DEFPUSHBUTTON,
                              (int)(316 * s), (int)(292 * s), (int)(120 * s), (int)(34 * s), p, (HMENU)IDC_GO, nullptr, nullptr);
    SendMessageW(go, WM_SETFONT, (WPARAM)g_font, TRUE);
    Label(p, IDC_STATUS, 24, 336, 412, 52, L"", s, g_font);
    SetFocus(GetDlgItem(p, IDC_ADDR));
}
