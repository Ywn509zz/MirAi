// MirAi Station pour Windows — en-tête commun.
#pragma once
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <wrl/client.h>

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

using Microsoft::WRL::ComPtr;

// UTF-8 <-> UTF-16
std::wstring W(const std::string& s);
std::string U8(const std::wstring& s);

// Journal : %LOCALAPPDATA%\MirAi\station.log (et la console de débogage)
void Log(const char* fmt, ...);

// Dossier de l'exécutable
std::wstring ExeDir();

// Horloge précise en secondes
double Now();

// Mode test (variable d'environnement STATION_TEST=1)
bool TestMode();
