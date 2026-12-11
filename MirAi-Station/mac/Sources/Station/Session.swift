import AppKit
import CoreVideo
import Security

/// Une connexion au téléphone : serveur, vidéo, commandes, presse-papiers.
final class Session {
    let adb: Adb
    let device: Device
    let view: StationView
    private let port = 27183
    // Partagés entre le fil réseau, le fil principal et le nettoyage différé : protégés par linkLock.
    private var server: Process?
    private var video: Socket?
    private var control: Socket?
    private var closed = false
    private let linkLock = NSLock()
    /// Marque le serveur de cette session sur le téléphone (argument ignoré par le serveur) :
    /// le nettoyage forcé ne tue que lui, jamais celui d'une session plus récente.
    private let runId = "sid=" + Session.randomToken().prefix(12)
    private let decoder = Video()
    private let sendQueue = DispatchQueue(label: "station.send")
    private(set) var videoSize = CGSize.zero
    private var pasteboardCount = NSPasteboard.general.changeCount

    // Statistiques (lues sur le fil principal)
    private var frames = 0, bytes = 0
    private let statLock = NSLock()
    private var statsTimer: Timer?
    /// Fréquence que le téléphone tient vraiment (encodeur et écran).
    private(set) var maxFps = 60

    var onEnd: ((String) -> Void)?
    var onStats: ((_ fps: Int, _ mbps: Double) -> Void)?

    init(adb: Adb, device: Device, view: StationView) {
        self.adb = adb
        self.device = device
        self.view = view
        maxFps = device.refresh
    }

    /// Liaison utilisée : « direct » (Wi‑Fi local, sans adb pour l'image) ou « adb ».
    private(set) var linkKind = "adb"

    func start() {
        let size = view.wantedSize()
        guard let jar = Bundle.main.url(forResource: "mirai-station", withExtension: "jar") else {
            onEnd?("Serveur Station introuvable dans l'app."); return
        }
        // Fréquence de l'écran du Mac : inutile d'envoyer plus, et le téléphone s'y cale.
        let macHz = Session.macRefresh(view.window?.screen)
        let fps = min(Prefs.fps, macHz)
        let base = ["w=\(size.w)", "h=\(size.h)", "dpi=\(size.dpi)", "fps=\(fps)", "hz=\(macHz)",
                    "panel=\(Prefs.panelOff ? "off" : "on")", "perf=\(Prefs.boost ? "on" : "off")", runId]
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            // En Wi‑Fi : liaison directe (le téléphone écoute sur le réseau local, protégé par
            // un code à usage unique). Sinon, ou si elle échoue : tunnel adb.
            if device.wireless, let ip = phoneAddress() {
                let token = Session.randomToken()
                if let links = launch(jar, base + ["tcp=\(directPort)", "token=\(token)"],
                                      connect: { Socket(port: self.directPort, host: ip) }, token: token) {
                    linkKind = "direct"
                    run(links)
                    return
                }
                if isClosed { return }
                print("[station] liaison directe impossible, passage par adb")
            }
            // Fermée pendant la tentative directe : pas de nouveau serveur.
            guard !isClosed else { return }
            adb.run(["-s", device.serial, "forward", "tcp:\(port)", "localabstract:mirai_station"])
            if let links = launch(jar, base, connect: { Socket(port: self.port) }, token: nil) {
                linkKind = "adb"
                run(links)
            } else {
                end("Le téléphone ne répond pas. Vérifiez que l'app MirAi est installée.")
            }
        }
    }

    private let directPort = 27184

    /// Fréquence à laquelle le Mac affiche vraiment sur l'écran de la fenêtre.
    /// (Un écran annoncé à 144 Hz peut n'être alimenté qu'à 60 Hz : on lit l'horloge d'affichage.)
    static func macRefresh(_ screen: NSScreen? = nil) -> Int {
        let s = screen ?? NSScreen.main
        let id = (s?.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber)?.uint32Value
            ?? CGMainDisplayID()
        var link: CVDisplayLink?
        CVDisplayLinkCreateWithCGDisplay(id, &link)
        if let link {
            let p = CVDisplayLinkGetNominalOutputVideoRefreshPeriod(link)
            if p.timeValue > 0 { return Int((Double(p.timeScale) / Double(p.timeValue)).rounded()) }
        }
        return 60
    }

    private var isClosed: Bool { linkLock.lock(); defer { linkLock.unlock() }; return closed }

    private func currentServer() -> Process? { linkLock.lock(); defer { linkLock.unlock() }; return server }

    private func run(_ links: (Socket, Socket)) {
        linkLock.lock()
        if closed {
            linkLock.unlock()
            // Fermée pendant la connexion : on coupe aussitôt, le serveur remet le téléphone en état.
            links.0.shutdown()
            links.1.shutdown()
            return
        }
        video = links.0
        control = links.1
        linkLock.unlock()
        DispatchQueue.main.async { self.startStats() }
        readVideo(links.0)
    }

    /// Lance le serveur et ouvre les deux connexions (vidéo puis commandes).
    private func launch(_ jar: URL, _ args: [String], connect: @escaping () -> Socket?,
                        token: String?) -> (Socket, Socket)? {
        guard !isClosed else { return nil }
        let ready = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var signaled = false
        currentServer()?.terminate()
        do {
            let p = try adb.startServer(on: device, jar: jar, port: port, args: args) { line in
                print(line)
                lock.lock(); defer { lock.unlock() }
                if line.contains("en attente du Mac") && !signaled { signaled = true; ready.signal() }
            }
            linkLock.lock(); server = p; linkLock.unlock()
        } catch {
            return nil
        }
        if ready.wait(timeout: .now() + 12) == .timedOut { return nil }
        if isClosed {
            // Fermée pendant le démarrage : notre serveur (et lui seul) est arrêté avant d'avoir
            // touché au téléphone (il attend encore le Mac).
            currentServer()?.terminate()
            adb.run(["-s", device.serial, "shell", "pkill -f \(runId)"])
            return nil
        }
        guard let v = connect() else { return nil }
        if let token { v.write(Data(token.utf8)) }
        Thread.sleep(forTimeInterval: 0.1)
        guard let c = connect() else { v.shutdown(); return nil }
        if let token { c.write(Data(token.utf8)) }
        return (v, c)
    }

    /// Adresse IPv4 du téléphone sur le Wi‑Fi.
    private func phoneAddress() -> String? {
        let out = adb.run(["-s", device.serial, "shell", "ip -4 addr show wlan0"])
        guard let r = out.range(of: #"inet (\d+\.\d+\.\d+\.\d+)"#, options: .regularExpression) else { return nil }
        return String(out[r].dropFirst(5))
    }

    private static func randomToken() -> String {
        var b = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, b.count, &b)
        return b.map { String(format: "%02x", $0) }.joined()
    }

    private func end(_ reason: String) {
        DispatchQueue.main.async {
            self.linkLock.lock()
            let wasClosed = self.closed
            self.closed = true
            self.linkLock.unlock()
            guard !wasClosed else { return }
            self.statsTimer?.invalidate()
            self.onEnd?(reason)
        }
    }

    private func startStats() {
        // Session fermée entre-temps : pas de minuteur qui tournerait pour rien.
        guard !isClosed else { return }
        statsTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            guard let self else { return }
            self.statLock.lock()
            let f = self.frames, b = self.bytes
            self.frames = 0; self.bytes = 0
            self.statLock.unlock()
            self.onStats?(f, Double(b) * 8 / 1e6)
            dbg(String(format: "reçues %d/s, tampon %.0f ms", f, self.view.display.bufferDelay * 1000))
        }
    }

    private func readVideo(_ s: Socket) {
        var first = true
        while let head = s.read(13) {
            let kind = head[0]
            let size = Int(head.be(9, UInt32.self))
            // Flux corrompu (taille absurde) : on arrête la session plutôt que de planter.
            guard size <= Session.maxPacket, let body = s.read(size) else { break }
            switch kind {
            case 3:
                guard body.count >= 8 else { continue }
                let w = CGFloat(body.be(0, Int32.self)), h = CGFloat(body.be(4, Int32.self))
                DispatchQueue.main.async {
                    self.videoSize = CGSize(width: w, height: h)
                }
            case 1:
                _ = decoder.config(body)
            case 4:
                let info = String(decoding: body, as: UTF8.self)
                let pairs = Dictionary(info.split(separator: ";").compactMap { p -> (String, String)? in
                    let kv = p.split(separator: "=", maxSplits: 1)
                    return kv.count == 2 ? (String(kv[0]), String(kv[1])) : nil
                }, uniquingKeysWith: { $1 })
                let enc = Int(pairs["fps"] ?? "") ?? 60
                let panel = Int(pairs["panel"] ?? "") ?? 60
                DispatchQueue.main.async { self.maxFps = min(enc, panel) }
            case 5:
                let text = String(decoding: body, as: UTF8.self)
                DispatchQueue.main.async {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(text, forType: .string)
                    self.pasteboardCount = pb.changeCount
                }
            default:
                guard let sample = decoder.sample(body) else { continue }
                let n = size
                view.display.decode(sample, pts: head.be(1, Int64.self))
                // Compteurs sans passer par le fil principal (il doit rester libre pour l'affichage).
                statLock.lock(); frames += 1; bytes += n; statLock.unlock()
                if first {
                    first = false
                    DispatchQueue.main.async {
                        self.view.setStatus(nil)
                        self.autoScrollIfAsked()
                    }
                }
            }
        }
        end("Connexion au téléphone perdue.")
    }

    /// Plus gros paquet accepté du téléphone (une image clé en fait bien moins).
    private static let maxPacket = 64 << 20

    /// Test (STATION_AUTOSCROLL=1) : ouvre la 1re app du dock et la fait défiler en continu.
    private func autoScrollIfAsked() {
        guard ProcessInfo.processInfo.environment["STATION_AUTOSCROLL"] != nil else { return }
        DispatchQueue.global().async { [weak self] in
            Thread.sleep(forTimeInterval: 2)
            guard let self else { return }
            let w = Int32(self.videoSize.width), h = Int32(self.videoSize.height)
            let k = Float(w) / 1280
            let x = Int32(Float(640) * k), y = Int32(Float(732) * Float(h) / 780)
            self.mouse(2, x, y, 0); self.mouse(0, x, y, 1); self.mouse(1, x, y, 0)
            Thread.sleep(forTimeInterval: 2.5)
            var dir: Float = -1
            for i in 0..<100_000 where !self.isClosed {
                self.scroll(w / 2, h / 2, 0, dir * 0.6)
                if i % 60 == 59 { dir = -dir }
                usleep(12_000)
            }
        }
    }

    private func send(_ m: Msg) {
        sendQueue.async { [weak self] in
            guard let self else { return }
            self.linkLock.lock(); let c = self.control; self.linkLock.unlock()
            _ = c?.write(m.data)
        }
    }

    func mouse(_ action: UInt8, _ x: Int32, _ y: Int32, _ buttons: Int32) {
        var m = Msg(1); m.u8(action); m.i32(x); m.i32(y); m.i32(buttons); send(m)
    }

    func scroll(_ x: Int32, _ y: Int32, _ h: Float, _ v: Float) {
        var m = Msg(2); m.i32(x); m.i32(y); m.f32(h); m.f32(v); send(m)
    }

    func key(_ action: UInt8, _ code: Int32, _ meta: Int32) {
        var m = Msg(3); m.u8(action); m.i32(code); m.i32(meta); send(m)
    }

    func text(_ t: String) {
        var m = Msg(4); m.bytes(Data(t.utf8)); send(m)
    }

    func resize(_ w: Int, _ h: Int, _ dpi: Int) {
        var m = Msg(5); m.i32(Int32(w)); m.i32(Int32(h)); m.i32(Int32(dpi)); send(m)
    }

    /// Envoie le presse-papiers du Mac au téléphone s'il a changé (avant un collage).
    func pushPasteboard() {
        let pb = NSPasteboard.general
        guard pb.changeCount != pasteboardCount, let t = pb.string(forType: .string) else { return }
        pasteboardCount = pb.changeCount
        var m = Msg(6); m.bytes(Data(t.utf8)); send(m)
    }

    func setPanel(on: Bool) {
        var m = Msg(7); m.u8(on ? 1 : 0); send(m)
    }

    func setFps(_ fps: Int) {
        var m = Msg(8); m.i32(Int32(fps)); send(m)
    }

    func stop() {
        linkLock.lock()
        closed = true
        let v = video, c = control
        linkLock.unlock()
        statsTimer?.invalidate()
        // Couper la liaison d'abord : le serveur voit la déconnexion, rallume l'écran du
        // téléphone et ferme le bureau proprement. Le nettoyage forcé ne vient qu'après.
        v?.shutdown()
        c?.shutdown()
        view.display.shutdown()
        DispatchQueue.global().asyncAfter(deadline: .now() + 2) { [self] in
            // Seulement si notre serveur tourne encore (sinon il s'est arrêté proprement), et lui
            // seul (runId) : une nouvelle session sur le même téléphone n'est jamais touchée.
            guard let server = currentServer(), server.isRunning else { return }
            server.terminate()
            adb.run(["-s", device.serial, "shell", "pkill -f \(runId)"])
        }
    }
}
