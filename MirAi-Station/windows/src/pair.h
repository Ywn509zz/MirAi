// Fenêtre « Associer un téléphone » : débogage sans fil d'Android (code à 6 chiffres).
#pragma once
#include "adb.h"

#define WM_PAIR_DONE (WM_APP + 20)   // lParam : std::wstring* message ; envoyé à la fenêtre d'accueil

void ShowPairWindow(HINSTANCE inst, HWND owner, Adb& adb);
HWND PairWindow();   // fenêtre d'association ouverte, ou nullptr
