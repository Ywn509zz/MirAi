#include "adb.h"
#include "prefs.h"

#include <algorithm>
#include <cmath>
#include <set>
#include <sstream>
#include <thread>

static std::wstring Quote(const std::string& a) {
    std::wstring w = W(a);
    if (w.find_first_of(L" \t\"") == std::wstring::npos && !w.empty()) return w;
    std::wstring q = L"\"";
    for (wchar_t c : w) { if (c == L'"') q += L'\\'; q += c; }
    return q + L"\"";
}

bool Adb::init() {
    std::vector<std::wstring> cand = {
        ExeDir() + L"\\platform-tools\\adb.exe",
    };
    wchar_t buf[MAX_PATH];
    if (GetEnvironmentVariableW(L"USERPROFILE", buf, MAX_PATH)) cand.push_back(std::wstring(buf) + L"\\MirAi\\platform-tools\\adb.exe");
    if (GetEnvironmentVariableW(L"LOCALAPPDATA", buf, MAX_PATH)) cand.push_back(std::wstring(buf) + L"\\Android\\Sdk\\platform-tools\\adb.exe");
    for (auto& c : cand) {
        if (GetFileAttributesW(c.c_str()) != INVALID_FILE_ATTRIBUTES) { path = c; return true; }
    }
    if (SearchPathW(nullptr, L"adb.exe", nullptr, MAX_PATH, buf, nullptr)) { path = buf; return true; }
    return false;
}

std::string Adb::run(const std::vector<std::string>& args, DWORD timeoutMs) {
    std::wstring cmd = L"\"" + path + L"\"";
    for (auto& a : args) cmd += L" " + Quote(a);

    SECURITY_ATTRIBUTES sa{ sizeof sa, nullptr, TRUE };
    HANDLE rd, wr;
    CreatePipe(&rd, &wr, &sa, 0);
    SetHandleInformation(rd, HANDLE_FLAG_INHERIT, 0);
    STARTUPINFOW si{ sizeof si };
    si.dwFlags = STARTF_USESTDHANDLES;
    si.hStdOutput = wr;
    si.hStdError = wr;
    si.hStdInput = nullptr;
    PROCESS_INFORMATION pi{};
    std::string out;
    if (CreateProcessW(nullptr, cmd.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
        CloseHandle(wr);
        wr = nullptr;
        char b[4096];
        DWORD n;
        while (ReadFile(rd, b, sizeof b, &n, nullptr) && n > 0) out.append(b, n);
        WaitForSingleObject(pi.hProcess, timeoutMs);
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
    }
    if (wr) CloseHandle(wr);
    CloseHandle(rd);
    return out;
}

static std::vector<std::string> Lines(const std::string& s) {
    std::vector<std::string> v;
    std::stringstream ss(s);
    std::string l;
    while (std::getline(ss, l)) {
        while (!l.empty() && (l.back() == '\r' || l.back() == ' ')) l.pop_back();
        v.push_back(l);
    }
    return v;
}

// Téléphones en Wi‑Fi : ceux annoncés sur le réseau (mDNS), plus les adresses déjà vues
// (connexion directe sortante : marche même si le pare-feu bloque la découverte).
void Adb::discover() {
    // Requêtes envoyées à tout le réseau : coûteuses en Wi‑Fi (surtout un partage de connexion).
    // Une fois toutes les 30 s suffit ; la liste locale, elle, est relue à chaque fois.
    static double last = -1e9;
    if (Now() - last < 30) return;
    last = Now();
    auto known = run({ "devices" });
    std::vector<std::string> addrs;
    for (auto& l : Lines(run({ "mdns", "services" }))) {
        if (l.find("_adb-tls-connect._tcp") == std::string::npos) continue;
        auto p = l.find_last_of(" \t");
        if (p != std::string::npos) addrs.push_back(l.substr(p + 1));
    }
    std::string list = g_prefs.knownAddrs;
    for (size_t a = 0; a < list.size();) {
        size_t e = list.find(';', a);
        if (e == std::string::npos) e = list.size();
        if (e > a) addrs.push_back(list.substr(a, e - a));
        a = e + 1;
    }
    bool changed = false;
    for (auto& addr : addrs) {
        if (known.find(addr) == std::string::npos) {
            auto out = run({ "connect", addr }, 4000);
            if (out.find("connected to") == std::string::npos) continue;
        }
        if (g_prefs.knownAddrs.find(addr) == std::string::npos) {
            g_prefs.knownAddrs += (g_prefs.knownAddrs.empty() ? "" : ";") + addr;
            changed = true;
        }
    }
    if (changed) g_prefs.save();
}

std::vector<Device> Adb::devices() {
    discover();
    auto lines = Lines(run({ "devices", "-l" }));
    if (!lines.empty()) lines.erase(lines.begin());
    // Préférer USB, puis une adresse IP, puis le nom mDNS (adb liste parfois le même deux fois).
    auto rank = [](const std::string& l) {
        if (l.find("._adb-tls-connect.") != std::string::npos) return 2;
        auto sp = l.find(' ');
        return l.substr(0, sp).find(':') != std::string::npos ? 1 : 0;
    };
    std::stable_sort(lines.begin(), lines.end(), [&](auto& a, auto& b) { return rank(a) < rank(b); });
    std::set<std::string> seen;
    std::vector<Device> out;
    for (auto& l : lines) {
        auto pos = l.find(" device ");
        if (pos == std::string::npos) continue;
        std::string serial = l.substr(0, pos);
        while (!serial.empty() && serial.back() == ' ') serial.pop_back();
        if (serial.rfind("emulator-", 0) == 0) continue;
        std::string model = serial;
        auto m = l.find("model:");
        if (m != std::string::npos) {
            model = l.substr(m + 6, l.find(' ', m) - m - 6);
            std::replace(model.begin(), model.end(), '_', ' ');
        }
        if (!seen.insert(model).second) continue;
        out.push_back(detail(serial, model));
    }
    return out;
}

Device Adb::detail(const std::string& serial, const std::string& model) {
    {
        std::lock_guard<std::mutex> g(lock_);
        for (auto& d : cache_) if (d.serial == serial) return d;
    }
    auto lines = Lines(run({ "-s", serial, "shell",
        "settings get global device_name; getprop ro.build.version.release; "
        "dumpsys display | grep -o -E '(refreshRate=|renderFrameRate )[0-9.]+' | head -40" }));
    Device d{ serial, model };
    std::string name = lines.empty() ? "" : lines[0];
    std::string dashed = name;
    std::replace(dashed.begin(), dashed.end(), '-', ' ');
    static const std::pair<const char*, const char*> known[] = {
        { "SM G930F", "Galaxy S7" }, { "SM G935F", "Galaxy S7 edge" }, { "SM A525F", "Galaxy A52" } };
    if (name.empty() || name == "null" || dashed == model) {
        name = model;
        for (auto& k : known) if (model == k.first) name = k.second;
    }
    d.name = name;
    if (lines.size() > 1) d.android = lines[1];
    double best = 0;
    for (size_t i = 2; i < lines.size(); i++) {
        auto p = lines[i].find_last_of("= ");
        if (p != std::string::npos) best = std::max(best, atof(lines[i].c_str() + p + 1));
    }
    if (best > 0) {
        d.refresh = (int)std::lround(best);
        for (int s : { 60, 90, 120, 144 }) if (std::fabs(s - best) < 1.5) d.refresh = s;
    }
    std::lock_guard<std::mutex> g(lock_);
    cache_.push_back(d);
    return d;
}

std::string Adb::phoneAddress(const Device& d) {
    auto out = run({ "-s", d.serial, "shell", "ip -4 addr show wlan0" });
    auto p = out.find("inet ");
    if (p == std::string::npos) return {};
    p += 5;
    auto e = out.find('/', p);
    return out.substr(p, e - p);
}

bool Adb::startServer(const Device& d, const std::wstring& jar, const std::vector<std::string>& args,
                      AdbProcess& proc, std::function<void(const std::string&)> onLine) {
    const std::string remote = "/data/local/tmp/mirai-station.jar";
    run({ "-s", d.serial, "shell", "pkill -f com.mirai.station.Server" });
    run({ "-s", d.serial, "push", U8(jar), remote });
    std::string cmd = "CLASSPATH=" + remote + " app_process / com.mirai.station.Server";
    for (auto& a : args) cmd += " " + a;
    std::wstring line = L"\"" + path + L"\" -s " + Quote(d.serial) + L" shell " + Quote(cmd);
    return proc.start(line, std::move(onLine));
}

// ---------- AdbProcess

AdbProcess::~AdbProcess() { stop(); }

bool AdbProcess::start(const std::wstring& cmdline, std::function<void(const std::string&)> onLine) {
    stop();
    SECURITY_ATTRIBUTES sa{ sizeof sa, nullptr, TRUE };
    HANDLE wr;
    CreatePipe(&out_, &wr, &sa, 0);
    SetHandleInformation(out_, HANDLE_FLAG_INHERIT, 0);
    STARTUPINFOW si{ sizeof si };
    si.dwFlags = STARTF_USESTDHANDLES;
    si.hStdOutput = wr;
    si.hStdError = wr;
    std::wstring cmd = cmdline;
    BOOL ok = CreateProcessW(nullptr, cmd.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi_);
    CloseHandle(wr);
    if (!ok) { CloseHandle(out_); out_ = nullptr; return false; }
    HANDLE h = out_;
    reader_ = new std::thread([h, onLine] {
        std::string pending;
        char b[1024];
        DWORD n;
        while (ReadFile(h, b, sizeof b, &n, nullptr) && n > 0) {
            pending.append(b, n);
            size_t p;
            while ((p = pending.find('\n')) != std::string::npos) {
                std::string l = pending.substr(0, p);
                if (!l.empty() && l.back() == '\r') l.pop_back();
                onLine(l);
                pending.erase(0, p + 1);
            }
        }
    });
    return true;
}

void AdbProcess::stop() {
    if (pi_.hProcess) {
        TerminateProcess(pi_.hProcess, 0);
        WaitForSingleObject(pi_.hProcess, 2000);
        CloseHandle(pi_.hProcess);
        CloseHandle(pi_.hThread);
        pi_ = {};
    }
    if (reader_) { reader_->join(); delete reader_; reader_ = nullptr; }
    if (out_) { CloseHandle(out_); out_ = nullptr; }
}
