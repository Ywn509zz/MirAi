// Une connexion au téléphone : serveur, vidéo, commandes, presse-papiers.
// En Wi‑Fi : liaison directe (code à usage unique), repli sur adb. En USB : tunnel adb du câble.
#pragma once
#include "adb.h"
#include "decoder.h"
#include "net.h"
#include "prefs.h"
#include "renderer.h"

#include <memory>

#define WM_STATION_END    (WM_APP + 1)   // lParam : std::string* raison
#define WM_STATION_CLIP   (WM_APP + 2)   // lParam : std::wstring* texte venu du téléphone
#define WM_STATION_READY  (WM_APP + 3)

class Session {
public:
    Session(Adb& adb, Device d, Renderer& r, HWND notify);
    ~Session();
    void start(int w, int h, int dpi, int fps, int hz);
    void stop();

    const Device& device() const { return device_; }
    UINT videoW() const { return vidW_; }
    UINT videoH() const { return vidH_; }
    bool direct() const { return direct_; }
    int maxFps() const { return maxFps_; }
    int takeFrames() { return frames_.exchange(0); }
    int64_t takeBytes() { return bytes_.exchange(0); }

    void mouse(uint8_t action, int x, int y, int buttons);
    void scroll(int x, int y, float h, float v);
    void key(uint8_t action, int code, int meta);
    void text(const std::string& utf8);
    void resize(int w, int h, int dpi);
    void pushClipboard(const std::string& utf8);
    void setPanel(bool on);
    void setFps(int fps);

private:
    void run(std::vector<std::string> args);
    bool launch(const std::vector<std::string>& args, const std::string& host, int port, const std::string& token);
    void readVideo();
    void send(const Msg& m);
    void end(const std::string& reason);

    Adb& adb_;
    Device device_;
    Renderer& renderer_;
    HWND notify_;
    std::unique_ptr<AdbProcess> server_;
    Socket video_, control_;
    Decoder decoder_;
    std::thread thread_;
    std::atomic<bool> closed_{ false };
    std::atomic<bool> direct_{ false };
    std::atomic<UINT> vidW_{ 0 }, vidH_{ 0 };
    std::atomic<int> maxFps_{ 60 };
    std::atomic<int> frames_{ 0 };
    std::atomic<int64_t> bytes_{ 0 };
    double arrival_ = 0;   // heure de réception de l'image en cours (fil de lecture)
};
