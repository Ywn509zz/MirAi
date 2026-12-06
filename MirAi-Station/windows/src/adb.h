// Pilote adb : liste les téléphones, envoie et lance le serveur Station.
#pragma once
#include "common.h"

struct Device {
    std::string serial, model, name, android;
    int refresh = 60;
    // Liaison directe : câble USB ou réseau local (débogage sans fil). Jamais internet.
    bool wireless() const {
        return serial.find(':') != std::string::npos || serial.find("._adb-tls-connect.") != std::string::npos;
    }
};

// Processus adb lancé en arrière-plan (le serveur Station), avec ses lignes de sortie.
class AdbProcess {
public:
    ~AdbProcess();
    bool start(const std::wstring& cmdline, std::function<void(const std::string&)> onLine);
    void stop();
private:
    PROCESS_INFORMATION pi_{};
    HANDLE out_ = nullptr;
    std::thread* reader_ = nullptr;
};

class Adb {
public:
    bool init();                                  // trouve adb.exe
    std::string run(const std::vector<std::string>& args, DWORD timeoutMs = 15000);
    std::vector<Device> devices();
    void discover();
    std::string phoneAddress(const Device& d);    // IPv4 Wi‑Fi du téléphone
    // Envoie le serveur et le lance ; « onLine » reçoit sa sortie.
    bool startServer(const Device& d, const std::wstring& jar, const std::vector<std::string>& args,
                     AdbProcess& proc, std::function<void(const std::string&)> onLine);
    std::wstring path;
private:
    Device detail(const std::string& serial, const std::string& model);
    std::mutex lock_;
    std::vector<Device> cache_;
};
