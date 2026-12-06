#include "prefs.h"

#include <shlobj.h>

Prefs g_prefs;

static std::wstring IniPath() {
    wchar_t* base = nullptr;
    std::wstring path;
    if (SUCCEEDED(SHGetKnownFolderPath(FOLDERID_RoamingAppData, 0, nullptr, &base))) {
        std::wstring dir = std::wstring(base) + L"\\MirAi";
        CreateDirectoryW(dir.c_str(), nullptr);
        path = dir + L"\\Station.ini";
        CoTaskMemFree(base);
    }
    return path;
}

static int GetI(const wchar_t* k, int def, const std::wstring& ini) {
    return (int)GetPrivateProfileIntW(L"Station", k, def, ini.c_str());
}

static void SetI(const wchar_t* k, int v, const std::wstring& ini) {
    WritePrivateProfileStringW(L"Station", k, std::to_wstring(v).c_str(), ini.c_str());
}

void Prefs::load() {
    auto ini = IniPath();
    fps = GetI(L"fps", fps, ini);
    quality = GetI(L"quality", quality, ini);
    renderScale = GetI(L"renderScale", (int)(renderScale * 100), ini) / 100.f;
    panelOff = GetI(L"panelOff", panelOff, ini) != 0;
    boost = GetI(L"boost", boost, ini) != 0;
    fullscreen = GetI(L"fullscreen", fullscreen, ini) != 0;
    showStats = GetI(L"showStats", showStats, ini) != 0;
    wchar_t buf[256];
    GetPrivateProfileStringW(L"Station", L"lastDevice", L"", buf, 256, ini.c_str());
    lastDevice = U8(buf);
    wchar_t k[1024];
    GetPrivateProfileStringW(L"Station", L"knownAddrs", L"", k, 1024, ini.c_str());
    knownAddrs = U8(k);
}

void Prefs::save() const {
    auto ini = IniPath();
    SetI(L"fps", fps, ini);
    SetI(L"quality", quality, ini);
    SetI(L"renderScale", (int)(renderScale * 100 + 0.5f), ini);
    SetI(L"panelOff", panelOff, ini);
    SetI(L"boost", boost, ini);
    SetI(L"fullscreen", fullscreen, ini);
    SetI(L"showStats", showStats, ini);
    WritePrivateProfileStringW(L"Station", L"lastDevice", W(lastDevice).c_str(), ini.c_str());
    WritePrivateProfileStringW(L"Station", L"knownAddrs", W(knownAddrs).c_str(), ini.c_str());
}
