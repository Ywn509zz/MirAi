// Réglages gardés entre deux lancements (%APPDATA%\MirAi\Station.ini).
#pragma once
#include "common.h"

struct Prefs {
    int fps = 90;               // images par seconde demandées (plafonnées par le téléphone)
    int quality = 1;            // 0 = Économie (720p max), 1 = Net (1080p max)
    float renderScale = 0.75f;  // part des pixels calculés par le téléphone
    bool panelOff = true;       // écran du téléphone éteint pendant la session
    bool boost = true;          // bridage thermique assoupli
    bool fullscreen = true;     // session en plein écran
    bool showStats = false;
    std::string lastDevice;
    std::string knownAddrs;     // « ip:port;ip:port » des téléphones déjà vus en Wi‑Fi

    float maxWidth() const { return quality == 0 ? 1280.f : 1920.f; }
    void load();
    void save() const;
};

extern Prefs g_prefs;
