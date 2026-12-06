#include "net.h"

#pragma comment(lib, "ws2_32.lib")

bool Socket::connect(const std::string& host, int port, int timeoutMs) {
    static bool started = [] { WSADATA w; return WSAStartup(MAKEWORD(2, 2), &w) == 0; }();
    if (!started) return false;
    close();
    s_ = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s_ == INVALID_SOCKET) return false;
    BOOL one = TRUE;
    setsockopt(s_, IPPROTO_TCP, TCP_NODELAY, (const char*)&one, sizeof one);
    // Tampon de réception large : absorbe les à-coups du Wi‑Fi sans bloquer le téléphone.
    int rcv = 1 << 20;
    setsockopt(s_, SOL_SOCKET, SO_RCVBUF, (const char*)&rcv, sizeof rcv);
    DWORD to = 3000;
    setsockopt(s_, SOL_SOCKET, SO_SNDTIMEO, (const char*)&to, sizeof to);

    sockaddr_in a{};
    a.sin_family = AF_INET;
    a.sin_port = htons((u_short)port);
    inet_pton(AF_INET, host.c_str(), &a.sin_addr);

    // Connexion avec délai maximal
    u_long nb = 1;
    ioctlsocket(s_, FIONBIO, &nb);
    ::connect(s_, (sockaddr*)&a, sizeof a);
    fd_set w; FD_ZERO(&w); FD_SET(s_, &w);
    fd_set e; FD_ZERO(&e); FD_SET(s_, &e);
    timeval tv{ timeoutMs / 1000, (timeoutMs % 1000) * 1000 };
    int r = select(0, nullptr, &w, &e, &tv);
    nb = 0;
    ioctlsocket(s_, FIONBIO, &nb);
    if (r <= 0 || FD_ISSET(s_, &e)) { close(); return false; }
    return true;
}

bool Socket::readFully(void* buf, size_t n) {
    char* p = (char*)buf;
    while (n > 0) {
        int r = recv(s_, p, (int)std::min<size_t>(n, 1 << 20), 0);
        if (r <= 0) return false;
        p += r;
        n -= r;
    }
    return true;
}

bool Socket::write(const void* buf, size_t n) {
    std::lock_guard<std::mutex> g(wlock_);
    const char* p = (const char*)buf;
    while (n > 0) {
        int r = send(s_, p, (int)n, 0);
        if (r <= 0) return false;
        p += r;
        n -= r;
    }
    return true;
}

void Socket::close() {
    if (s_ != INVALID_SOCKET) {
        shutdown(s_, SD_BOTH);
        closesocket(s_);
        s_ = INVALID_SOCKET;
    }
}
