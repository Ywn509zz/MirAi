import AppKit

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate {
    private let home = HomeController()
    private var window: NSWindow?
    private var view: StationView?
    private var session: Session?
    private var fpsItems: [NSMenuItem] = []
    private var panelItem: NSMenuItem?
    private var statsItem: NSMenuItem?

    func applicationDidFinishLaunching(_ n: Notification) {
        buildMenu()
        home.onConnect = { [weak self] adb, d in self?.open(adb, d) }
        if let serial = ProcessInfo.processInfo.environment["STATION_SERIAL"], let adb = Adb(),
           let d = adb.devices().first(where: { $0.serial == serial }) {
            open(adb, d)
        } else {
            home.show()
        }
    }

    // MARK: Session

    private func open(_ adb: Adb, _ d: Device) {
        home.hide()
        let v = StationView(frame: NSRect(x: 0, y: 0, width: 1280, height: 780))
        let w = NSWindow(contentRect: v.frame,
                         styleMask: [.titled, .closable, .miniaturizable, .resizable],
                         backing: .buffered, defer: false)
        w.title = "MirAi Station · \(d.name)"
        w.appearance = NSAppearance(named: .darkAqua)
        w.contentView = v
        w.contentMinSize = NSSize(width: 720, height: 450)
        w.collectionBehavior = [.fullScreenPrimary]
        w.delegate = self
        w.setFrameAutosaveName("StationWindow")
        if !w.setFrameUsingName("StationWindow") { w.center() }
        w.makeKeyAndOrderFront(nil)
        w.makeFirstResponder(v)
        NSApp.activate(ignoringOtherApps: true)
        window = w
        view = v
        v.setStatus("Connexion à \(d.name)…")
        v.showStats(Prefs.showStats)

        let s = Session(adb: adb, device: d, view: v)
        s.onEnd = { [weak self] reason in self?.close(reason: reason) }
        s.onStats = { [weak self] fps, mbps in
            self?.view?.updateStats(fps: fps, max: self?.session?.maxFps ?? 60, mbps: mbps)
        }
        v.session = s
        session = s
        refreshMenu()
        s.start()
    }

    /// Fin de session : retour à l'accueil, avec la raison si ce n'est pas l'utilisateur.
    private func close(reason: String?) {
        session?.stop()
        session = nil
        let w = window
        window = nil
        view = nil
        w?.delegate = nil
        w?.close()
        refreshMenu()
        home.show(message: reason)
    }

    func windowWillClose(_ n: Notification) {
        if (n.object as? NSWindow) === window { close(reason: nil) }
    }

    func windowDidBecomeKey(_ n: Notification) {
        if (n.object as? NSWindow) === window { session?.pushPasteboard() }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag { home.show() }
        return true
    }

    func applicationWillTerminate(_ n: Notification) { session?.stop() }

    // MARK: Menus

    @objc private func changeDevice() { close(reason: nil) }

    @objc private func pickFps(_ item: NSMenuItem) {
        Prefs.fps = item.tag
        session?.setFps(item.tag)
        refreshMenu()
    }

    @objc private func togglePanel() {
        Prefs.panelOff.toggle()
        session?.setPanel(on: !Prefs.panelOff)
        refreshMenu()
    }

    @objc private func toggleStats() {
        Prefs.showStats.toggle()
        view?.showStats(Prefs.showStats)
        refreshMenu()
    }

    private func refreshMenu() {
        fpsItems.forEach { $0.state = $0.tag == Prefs.fps ? .on : .off }
        panelItem?.state = Prefs.panelOff ? .on : .off
        statsItem?.state = Prefs.showStats ? .on : .off
    }

    private func buildMenu() {
        let main = NSMenu()

        let appItem = NSMenuItem()
        main.addItem(appItem)
        let app = NSMenu()
        app.addItem(withTitle: "À propos de MirAi Station",
                    action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        app.addItem(.separator())
        app.addItem(withTitle: "Masquer MirAi Station", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        app.addItem(.separator())
        app.addItem(withTitle: "Quitter MirAi Station", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = app

        let stItem = NSMenuItem()
        main.addItem(stItem)
        let st = NSMenu(title: "Station")
        let change = st.addItem(withTitle: "Changer de téléphone…", action: #selector(changeDevice), keyEquivalent: "n")
        change.target = self
        st.addItem(.separator())
        let fpsMenu = NSMenu(title: "Fluidité")
        for f in [60, 90, 120, 144] {
            let i = fpsMenu.addItem(withTitle: "\(f) images par seconde", action: #selector(pickFps(_:)), keyEquivalent: "")
            i.tag = f
            i.target = self
            fpsItems.append(i)
        }
        let fpsItem = st.addItem(withTitle: "Fluidité", action: nil, keyEquivalent: "")
        fpsItem.submenu = fpsMenu
        panelItem = st.addItem(withTitle: "Écran du téléphone éteint", action: #selector(togglePanel), keyEquivalent: "")
        panelItem?.target = self
        statsItem = st.addItem(withTitle: "Afficher les statistiques", action: #selector(toggleStats), keyEquivalent: "i")
        statsItem?.target = self
        stItem.submenu = st

        let viewItem = NSMenuItem()
        main.addItem(viewItem)
        let vm = NSMenu(title: "Présentation")
        let fs = vm.addItem(withTitle: "Plein écran", action: #selector(NSWindow.toggleFullScreen(_:)), keyEquivalent: "f")
        fs.keyEquivalentModifierMask = [.control, .command]
        viewItem.submenu = vm

        let winItem = NSMenuItem()
        main.addItem(winItem)
        let win = NSMenu(title: "Fenêtre")
        win.addItem(withTitle: "Réduire", action: #selector(NSWindow.miniaturize(_:)), keyEquivalent: "m")
        win.addItem(withTitle: "Fermer", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        winItem.submenu = win
        NSApp.mainMenu = main
        NSApp.windowsMenu = win
        refreshMenu()
    }
}

let app = NSApplication.shared
app.setActivationPolicy(.regular)
let delegate = AppDelegate()
app.delegate = delegate
app.run()
