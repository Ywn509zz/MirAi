import AppKit
import AVFoundation

/// Une connexion au téléphone : serveur, vidéo, commandes, presse-papiers.
final class Session {
    let adb: Adb
    let device: Device
    let view: StationView
    private let port = 27183
    private var server: Process?
    private var video: Socket?
    private var control: Socket?
    private let decoder = Video()
    private let sendQueue = DispatchQueue(label: "station.send")
    private(set) var videoSize = CGSize.zero
    private var closed = false
    private var pasteboardCount = NSPasteboard.general.changeCount

    // Statistiques (lues sur le fil principal)
    private var frames = 0, bytes = 0
    private var statsTimer: Timer?
    /// Fréquence que le téléphone tient vraiment (encodeur et écran).
    private(set) var maxFps = 60

    var onEnd: ((String) -> Void)?
    var onReady: (() -> Void)?
    var onStats: ((_ fps: Int, _ mbps: Double) -> Void)?

    init(adb: Adb, device: Device, view: StationView) {
        self.adb = adb
        self.device = device
        self.view = view
        maxFps = device.refresh
    }

    func start() {
        let size = view.wantedSize()
        guard let jar = Bundle.main.url(forResource: "mirai-station", withExtension: "jar") else {
            onEnd?("Serveur Station introuvable dans l'app."); return
        }
        let args = ["w=\(size.w)", "h=\(size.h)", "dpi=\(size.dpi)", "fps=\(Prefs.fps)",
                    "panel=\(Prefs.panelOff ? "off" : "on")", "perf=\(Prefs.boost ? "on" : "off")"]
        let ready = DispatchSemaphore(value: 0)
        var signaled = false
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            do {
                server = try adb.startServer(on: device, jar: jar, port: port, args: args) { line in
                    print(line)
                    if line.contains("en attente du Mac") && !signaled { signaled = true; ready.signal() }
                }
            } catch {
                end("Impossible de lancer adb : \(error.localizedDescription)")
                return
            }
            if ready.wait(timeout: .now() + 12) == .timedOut {
                end("Le téléphone ne répond pas. Vérifiez que l'app MirAi est installée.")
                return
            }
            guard let v = Socket(port: port) else { end("Connexion vidéo refusée."); return }
            Thread.sleep(forTimeInterval: 0.1)
            guard let c = Socket(port: port) else { end("Connexion des commandes refusée."); return }
            video = v
            control = c
            DispatchQueue.main.async { self.startStats() }
            readVideo(v)
        }
    }

    private func end(_ reason: String) {
        DispatchQueue.main.async {
            guard !self.closed else { return }
            self.closed = true
            self.statsTimer?.invalidate()
            self.onEnd?(reason)
        }
    }

    private func startStats() {
        statsTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            guard let self else { return }
            self.onStats?(self.frames, Double(self.bytes) * 8 / 1e6)
            dbg("reçues \(self.frames)/s")
            self.frames = 0
            self.bytes = 0
        }
    }

    private func readVideo(_ s: Socket) {
        var first = true
        while let head = s.read(13) {
            let kind = head[0]
            let size = Int(head.be(9, UInt32.self))
            guard let body = s.read(size) else { break }
            switch kind {
            case 3:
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
                view.display.decode(sample)
                DispatchQueue.main.async {
                    self.frames += 1
                    self.bytes += n
                    if first {
                        first = false
                        self.view.setStatus(nil)
                        self.onReady?()
                        self.autoScrollIfAsked()
                    }
                }
            }
        }
        end("Connexion au téléphone perdue.")
    }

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
            for i in 0..<2000 where !self.closed {
                self.scroll(w / 2, h / 2, 0, dir * 0.6)
                if i % 60 == 59 { dir = -dir }
                usleep(12_000)
            }
        }
    }

    private func send(_ m: Msg) {
        sendQueue.async { [weak self] in _ = self?.control?.write(m.data) }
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
        closed = true
        statsTimer?.invalidate()
        // Couper la liaison d'abord : le serveur voit la déconnexion, rallume l'écran du
        // téléphone et ferme le bureau proprement. Le nettoyage forcé ne vient qu'après.
        video?.shutdown()
        control?.shutdown()
        let serial = device.serial
        let adb = self.adb
        let server = self.server
        DispatchQueue.global().asyncAfter(deadline: .now() + 2) {
            server?.terminate()
            adb.run(["-s", serial, "shell", "pkill -f com.mirai.station.Server"])
        }
    }
}
