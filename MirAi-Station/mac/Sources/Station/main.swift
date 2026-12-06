import AppKit
import AVFoundation

/// Une connexion au téléphone : serveur, vidéo, commandes.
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
    var onEnd: ((String) -> Void)?

    init(adb: Adb, device: Device, view: StationView) {
        self.adb = adb
        self.device = device
        self.view = view
    }

    func start() {
        let size = view.wantedSize()
        guard let jar = Bundle.main.url(forResource: "mirai-station", withExtension: "jar") else {
            onEnd?("Serveur Station introuvable dans l'app."); return
        }
        let ready = DispatchSemaphore(value: 0)
        var signaled = false
        DispatchQueue.global().async { [self] in
            do {
                server = try adb.startServer(on: device, jar: jar, port: port,
                                             width: size.w, height: size.h, dpi: size.dpi) { line in
                    print(line)
                    if line.contains("en attente du Mac") && !signaled { signaled = true; ready.signal() }
                }
            } catch {
                DispatchQueue.main.async { self.onEnd?("Impossible de lancer adb : \(error)") }
                return
            }
            if ready.wait(timeout: .now() + 10) == .timedOut {
                DispatchQueue.main.async { self.onEnd?("Le téléphone ne répond pas.") }
                return
            }
            guard let v = Socket(port: port) else {
                DispatchQueue.main.async { self.onEnd?("Connexion vidéo refusée.") }; return
            }
            Thread.sleep(forTimeInterval: 0.1)
            guard let c = Socket(port: port) else {
                DispatchQueue.main.async { self.onEnd?("Connexion des commandes refusée.") }; return
            }
            video = v
            control = c
            readVideo(v)
        }
    }

    private func readVideo(_ s: Socket) {
        while let head = s.read(13) {
            let kind = head[0]
            let size = Int(head.be(9, UInt32.self))
            guard let body = s.read(size) else { break }
            switch kind {
            case 3:
                let w = CGFloat(body.be(0, Int32.self)), h = CGFloat(body.be(4, Int32.self))
                DispatchQueue.main.async {
                    self.videoSize = CGSize(width: w, height: h)
                    self.view.display.flushAndRemoveImage()
                }
            case 1:
                if decoder.config(body) {
                    DispatchQueue.main.async { self.view.display.flush() }
                }
            default:
                if let sample = decoder.sample(body) {
                    DispatchQueue.main.async {
                        if self.view.display.status == .failed { self.view.display.flush() }
                        self.view.display.enqueue(sample)
                        self.view.setStatus(nil)
                    }
                }
            }
        }
        DispatchQueue.main.async {
            if !self.closed { self.onEnd?("Connexion au téléphone perdue.") }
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

    func stop() {
        closed = true
        video?.shutdown()
        control?.shutdown()
        server?.terminate()
        adb.run(["-s", device.serial, "shell", "pkill -f com.mirai.station.Server"])
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate {
    var window: NSWindow!
    var view: StationView!
    var session: Session?

    func applicationDidFinishLaunching(_ n: Notification) {
        buildMenu()
        view = StationView(frame: NSRect(x: 0, y: 0, width: 1280, height: 780))
        window = NSWindow(contentRect: view.frame,
                          styleMask: [.titled, .closable, .miniaturizable, .resizable],
                          backing: .buffered, defer: false)
        window.title = "MirAi Station"
        window.contentView = view
        window.contentMinSize = NSSize(width: 720, height: 450)
        window.delegate = self
        window.center()
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(view)
        NSApp.activate(ignoringOtherApps: true)
        connect()
    }

    func connect() {
        guard let adb = Adb() else {
            view.setStatus("adb introuvable. Installez les outils Android (platform-tools).")
            return
        }
        view.setStatus("Recherche d'un téléphone…")
        DispatchQueue.global().async {
            let devices = adb.devices()
            DispatchQueue.main.async { self.choose(devices, adb: adb) }
        }
    }

    private func choose(_ devices: [Device], adb: Adb) {
        if devices.isEmpty {
            view.setStatus("Aucun téléphone. Branchez-le en USB ou activez le débogage Wi‑Fi.")
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { self.connect() }
            return
        }
        var picked = devices[0]
        if let want = ProcessInfo.processInfo.environment["STATION_SERIAL"],
           let d = devices.first(where: { $0.serial == want }) {
            picked = d
        } else if devices.count > 1 {
            let alert = NSAlert()
            alert.messageText = "Quel téléphone utiliser ?"
            let pop = NSPopUpButton(frame: NSRect(x: 0, y: 0, width: 260, height: 26))
            pop.addItems(withTitles: devices.map { $0.model })
            alert.accessoryView = pop
            alert.addButton(withTitle: "Connecter")
            alert.runModal()
            picked = devices[pop.indexOfSelectedItem]
        }
        let name = deviceName(adb, picked)
        window.title = "MirAi Station · \(name)"
        view.setStatus("Connexion à \(name)…")

        let s = Session(adb: adb, device: picked, view: view)
        s.onEnd = { [weak self] reason in
            self?.view.setStatus(reason)
            self?.session = nil
        }
        view.session = s
        session = s
        s.start()
    }

    private func deviceName(_ adb: Adb, _ d: Device) -> String {
        let n = adb.run(["-s", d.serial, "shell", "settings get global device_name"])
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !n.isEmpty && n != "null" { return n }
        let known = ["SM G930F": "Galaxy S7", "SM G935F": "Galaxy S7 edge", "SM A525F": "Galaxy A52"]
        return known[d.model] ?? d.model
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }

    func applicationWillTerminate(_ n: Notification) { session?.stop() }

    private func buildMenu() {
        let main = NSMenu()
        let appItem = NSMenuItem()
        main.addItem(appItem)
        let app = NSMenu()
        app.addItem(withTitle: "Masquer MirAi Station", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        app.addItem(.separator())
        app.addItem(withTitle: "Quitter MirAi Station", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = app
        let winItem = NSMenuItem()
        main.addItem(winItem)
        let win = NSMenu(title: "Fenêtre")
        win.addItem(withTitle: "Réduire", action: #selector(NSWindow.miniaturize(_:)), keyEquivalent: "m")
        win.addItem(withTitle: "Fermer", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        winItem.submenu = win
        NSApp.mainMenu = main
    }
}

let app = NSApplication.shared
app.setActivationPolicy(.regular)
let delegate = AppDelegate()
app.delegate = delegate
app.run()
