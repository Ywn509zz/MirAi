// Connexion TCP vers le téléphone (direct en Wi‑Fi, ou tunnel adb sur 127.0.0.1).
#pragma once
#include "common.h"

class Socket {
public:
    ~Socket() { close(); }
    bool connect(const std::string& host, int port, int timeoutMs = 3000);
    bool readFully(void* buf, size_t n);
    bool write(const void* buf, size_t n);
    void close();
private:
    SOCKET s_ = INVALID_SOCKET;
    std::mutex wlock_;
};

// Messages vers le téléphone (gros-boutiste, comme DataInputStream côté Java).
struct Msg {
    std::vector<uint8_t> d;
    explicit Msg(uint8_t type) { d.push_back(type); }
    void u8(uint8_t v) { d.push_back(v); }
    void i32(int32_t v) { for (int i = 3; i >= 0; i--) d.push_back((uint8_t)((uint32_t)v >> (i * 8))); }
    void f32(float v) { int32_t i; memcpy(&i, &v, 4); i32(i); }
    void bytes(const std::string& s) { i32((int32_t)s.size()); d.insert(d.end(), s.begin(), s.end()); }
};

inline int64_t BE64(const uint8_t* p) { int64_t v = 0; for (int i = 0; i < 8; i++) v = (v << 8) | p[i]; return v; }
inline int32_t BE32(const uint8_t* p) { return (int32_t)((uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3]); }
