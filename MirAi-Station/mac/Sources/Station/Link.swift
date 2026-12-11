import Foundation

/// Socket TCP bloquante vers le tunnel adb (127.0.0.1:port).
final class Socket {
    private var fd: Int32 = -1

    init?(port: Int, host: String = "127.0.0.1", timeout: Int = 3) {
        fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return nil }
        var one: Int32 = 1
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = in_port_t(UInt16(port).bigEndian)
        addr.sin_addr.s_addr = inet_addr(host)
        // Tampon de réception large : absorbe les à-coups du Wi‑Fi sans bloquer le téléphone.
        var rcv: Int32 = 1 << 20
        setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv, socklen_t(MemoryLayout<Int32>.size))
        var tv = timeval(tv_sec: timeout, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        // Connexion non bloquante avec délai maximal : macOS n'applique pas SO_SNDTIMEO à
        // connect(), qui pourrait sinon attendre ~75 s une adresse injoignable.
        let flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags | O_NONBLOCK)
        var r = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if r != 0 && errno == EINPROGRESS {
            var p = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
            if poll(&p, 1, Int32(timeout * 1000)) == 1 {
                var err: Int32 = 0
                var len = socklen_t(MemoryLayout<Int32>.size)
                getsockopt(fd, SOL_SOCKET, SO_ERROR, &err, &len)
                r = err == 0 ? 0 : -1
            }
        }
        _ = fcntl(fd, F_SETFL, flags)
        if r != 0 { close(fd); fd = -1; return nil }
    }

    /// Le descripteur n'est fermé qu'ici : aucun autre fil ne peut alors s'en servir.
    deinit { if fd >= 0 { close(fd) } }

    /// Coupe la liaison (débloque les lectures et écritures en cours, sur n'importe quel fil).
    func shutdown() {
        if fd >= 0 { Darwin.shutdown(fd, SHUT_RDWR) }
    }

    /// Lit exactement n octets, nil si la connexion est fermée.
    func read(_ n: Int) -> Data? {
        var data = Data(count: n)
        var got = 0
        while got < n {
            let r = data.withUnsafeMutableBytes { buf in
                recv(fd, buf.baseAddress! + got, n - got, 0)
            }
            if r <= 0 { return nil }
            got += r
        }
        return data
    }

    @discardableResult
    func write(_ d: Data) -> Bool {
        d.withUnsafeBytes { buf in
            var sent = 0
            while sent < d.count {
                let r = send(fd, buf.baseAddress! + sent, d.count - sent, 0)
                if r <= 0 { return false }
                sent += r
            }
            return true
        }
    }
}

/// Construction des messages vers le téléphone (gros-boutiste, comme DataInputStream).
struct Msg {
    private(set) var data = Data()
    init(_ type: UInt8) { data.append(type) }
    mutating func u8(_ v: UInt8) { data.append(v) }
    mutating func i32(_ v: Int32) { withUnsafeBytes(of: v.bigEndian) { data.append(contentsOf: $0) } }
    mutating func f32(_ v: Float) { i32(Int32(bitPattern: v.bitPattern)) }
    mutating func bytes(_ b: Data) { i32(Int32(b.count)); data.append(b) }
}

extension Data {
    func be<T: FixedWidthInteger>(_ at: Int, _: T.Type) -> T {
        var v: T = 0
        for i in 0..<MemoryLayout<T>.size { v = (v << 8) | T(self[startIndex + at + i]) }
        return v
    }
}
