#include "session.h"

#include <bcrypt.h>
#include <memory>

#pragma comment(lib, "bcrypt.lib")

static const int kAdbPort = 27183;
static const int kDirectPort = 27184;

Session::Session(Adb& adb, Device d, Renderer& r, HWND notify)
    : adb_(adb), device_(std::move(d)), renderer_(r), notify_(notify) {}

Session::~Session() { stop(); }

void Session::start(int w, int h, int dpi, int fps, int hz) {
    std::vector<std::string> args = {
        "w=" + std::to_string(w), "h=" + std::to_string(h), "dpi=" + std::to_string(dpi),
        "fps=" + std::to_string(fps), "hz=" + std::to_string(hz),
        std::string("panel=") + (g_prefs.panelOff ? "off" : "on"),
        std::string("perf=") + (g_prefs.boost ? "on" : "off") };
    thread_ = std::thread([this, args] { run(args); });
}

static std::string RandomToken() {
    uint8_t b[16];
    BCryptGenRandom(nullptr, b, sizeof b, BCRYPT_USE_SYSTEM_PREFERRED_RNG);
    char hex[33];
    for (int i = 0; i < 16; i++) sprintf_s(hex + i * 2, 3, "%02x", b[i]);
    return hex;
}

void Session::run(std::vector<std::string> args) {
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    if (!decoder_.init(renderer_.device())) { end("Décodeur vidéo indisponible."); CoUninitialize(); return; }
    bool ok = false;
    // Wi‑Fi : liaison directe sur le réseau local, protégée par un code à usage unique.
    if (device_.wireless()) {
        std::string ip = adb_.phoneAddress(device_);
        if (!ip.empty()) {
            std::string token = RandomToken();
            auto a = args;
            a.push_back("tcp=" + std::to_string(kDirectPort));
            a.push_back("token=" + token);
            ok = launch(a, ip, kDirectPort, token);
            direct_ = ok;
            if (!ok) Log("liaison directe impossible, passage par adb");
        }
    }
    // USB (ou repli) : tunnel adb.
    if (!ok && !closed_) {
        adb_.run({ "-s", device_.serial, "forward", "tcp:" + std::to_string(kAdbPort), "localabstract:mirai_station" });
        ok = launch(args, "127.0.0.1", kAdbPort, "");
    }
    if (!ok) { end("Le téléphone ne répond pas. Vérifiez que l'app MirAi est installée."); CoUninitialize(); return; }
    Log("connecté à %s (%s)", device_.name.c_str(), direct_ ? "Wi-Fi direct" : "adb");
    readVideo();
    CoUninitialize();
}

bool Session::launch(const std::vector<std::string>& args, const std::string& host, int port, const std::string& token) {
    HANDLE ready = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    std::wstring jar = ExeDir() + L"\\mirai-station.jar";
    if (server_) server_->stop();
    server_ = std::make_unique<AdbProcess>();
    bool started = adb_.startServer(device_, jar, args, *server_, [ready](const std::string& l) {
        Log("téléphone : %s", l.c_str());
        if (l.find("en attente du Mac") != std::string::npos) SetEvent(ready);
    });
    DWORD w = started ? WaitForSingleObject(ready, 12000) : WAIT_TIMEOUT;
    CloseHandle(ready);
    if (w != WAIT_OBJECT_0 || closed_) return false;
    if (!video_.connect(host, port)) return false;
    if (!token.empty()) video_.write(token.data(), token.size());
    Sleep(100);
    if (!control_.connect(host, port)) { video_.close(); return false; }
    if (!token.empty()) control_.write(token.data(), token.size());
    return true;
}

void Session::readVideo() {
    std::vector<uint8_t> body;
    uint8_t head[13];
    bool first = true;
    auto out = [this](ID3D11Texture2D* tex, UINT sub, UINT tw, UINT th, int64_t pts) {
        renderer_.submit(tex, sub, tw, th, pts, arrival_);
    };
    while (!closed_ && video_.readFully(head, 13)) {
        uint8_t kind = head[0];
        int64_t pts = BE64(head + 1);
        uint32_t size = (uint32_t)BE32(head + 9);
        body.resize(size);
        if (size && !video_.readFully(body.data(), size)) break;
        switch (kind) {
        case 3: {   // nouvelle taille
            UINT w = (UINT)BE32(body.data()), h = (UINT)BE32(body.data() + 4);
            vidW_ = w; vidH_ = h;
            renderer_.setVideoSize(w, h);
            renderer_.clearQueue();
            decoder_.setSize(w, h);
            decoder_.reset();
            break;
        }
        case 1:     // SPS/PPS
            decoder_.config(body.data(), size);
            break;
        case 4: {   // infos : fps tenus par l'encodeur, fréquence de l'écran du téléphone
            std::string s(body.begin(), body.end());
            int enc = 60, panel = 60;
            auto p = s.find("fps="); if (p != std::string::npos) enc = atoi(s.c_str() + p + 4);
            p = s.find("panel="); if (p != std::string::npos) panel = atoi(s.c_str() + p + 6);
            maxFps_ = std::min(enc, panel);
            break;
        }
        case 5: {   // presse-papiers du téléphone
            auto* t = new std::wstring(W(std::string(body.begin(), body.end())));
            if (!PostMessageW(notify_, WM_STATION_CLIP, 0, (LPARAM)t)) delete t;
            break;
        }
        default:    // 0 image, 2 image clé
            arrival_ = Now();
            decoder_.frame(body.data(), size, pts, kind == 2, out);
            frames_++;
            bytes_ += size;
            if (first) { first = false; PostMessageW(notify_, WM_STATION_READY, 0, 0); }
        }
    }
    end("Connexion au téléphone perdue.");
}

void Session::end(const std::string& reason) {
    if (closed_.exchange(true)) return;
    auto* r = new std::string(reason);
    if (!PostMessageW(notify_, WM_STATION_END, 0, (LPARAM)r)) delete r;
}

void Session::stop() {
    closed_ = true;
    // Couper la liaison d'abord : le téléphone rallume son écran et remet ses réglages,
    // puis on ferme le processus adb du serveur.
    video_.close();
    control_.close();
    if (thread_.joinable()) thread_.join();
    decoder_.reset();
    // Laisser au serveur le temps de tout remettre avant de couper son processus adb.
    if (server_) {
        std::thread([p = std::move(server_)]() mutable { Sleep(2000); p->stop(); }).detach();
    }
}

void Session::send(const Msg& m) {
    if (!closed_) control_.write(m.d.data(), m.d.size());
}

void Session::mouse(uint8_t action, int x, int y, int buttons) {
    Msg m(1); m.u8(action); m.i32(x); m.i32(y); m.i32(buttons); send(m);
}
void Session::scroll(int x, int y, float h, float v) {
    Msg m(2); m.i32(x); m.i32(y); m.f32(h); m.f32(v); send(m);
}
void Session::key(uint8_t action, int code, int meta) {
    Msg m(3); m.u8(action); m.i32(code); m.i32(meta); send(m);
}
void Session::text(const std::string& utf8) { Msg m(4); m.bytes(utf8); send(m); }
void Session::resize(int w, int h, int dpi) { Msg m(5); m.i32(w); m.i32(h); m.i32(dpi); send(m); }
void Session::pushClipboard(const std::string& utf8) { Msg m(6); m.bytes(utf8); send(m); }
void Session::setPanel(bool on) { Msg m(7); m.u8(on ? 1 : 0); send(m); }
void Session::setFps(int fps) { Msg m(8); m.i32(fps); send(m); }
