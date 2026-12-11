import AppKit

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate, NSMenuDelegate {
    private let home = HomeController()
    private var window: NSWindow?
    private var view: StationView?
    private var session: Session?
    private var fpsItems: [NSMenuItem] = []
    private var panelItem: NSMenuItem?
    private var statsItem: NSMenuItem?
    private var scaleItems: [NSMenuItem] = []
    private let deviceMenu = NSMenu(title: "Téléphone")
    private var devicePopup: NSPopUpButton?
    private var known: [Device] = []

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
        w.isReleasedWhenClosed = false   // sinon AppKit la libère une 2e fois à la fermeture (plantage)
        w.appearance = NSAppearance(named: .darkAqua)
        w.contentView = v
        w.contentMinSize = NSSize(width: 720, height: 450)
        w.collectionBehavior = [.fullScreenPrimary]
        w.delegate = self
        w.setFrameAutosaveName("StationWindow")
        if !w.setFrameUsingName("StationWindow") { w.center() }
        w.addTitlebarAccessoryViewController(deviceSwitcher(current: d, adb: adb))
        w.makeKeyAndOrderFront(nil)
        w.makeFirstResponder(v)
        NSApp.activate(ignoringOtherApps: true)
        window = w
        if Prefs.fullscreen { DispatchQueue.main.async { w.toggleFullScreen(nil) } }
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
    private func close(reason: String?, showHome: Bool = true) {
        session?.stop()
        session = nil
        let w = window
        window = nil
        view = nil
        w?.delegate = nil
        w?.close()
        refreshMenu()
        if showHome { home.show(message: reason) }
    }

    func windowWillClose(_ n: Notification) {
        if (n.object as? NSWindow) === window { close(reason: nil) }
    }

    func windowDidEnterFullScreen(_ n: Notification) {
        if (n.object as? NSWindow) === window { Prefs.fullscreen = true }
    }

    func windowDidExitFullScreen(_ n: Notification) {
        if (n.object as? NSWindow) === window, session != nil { Prefs.fullscreen = false }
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

    // MARK: Changer de téléphone

    /// Sélecteur dans la barre de titre : passer d'un téléphone à l'autre sans revenir à l'accueil.
    private func deviceSwitcher(current: Device, adb: Adb) -> NSTitlebarAccessoryViewController {
        let pop = NSPopUpButton(frame: NSRect(x: 0, y: 0, width: 190, height: 24), pullsDown: false)
        pop.bezelStyle = .recessed
        pop.controlSize = .small
        pop.font = .systemFont(ofSize: 12, weight: .medium)
        pop.target = self
        pop.action = #selector(switcherPicked(_:))
        devicePopup = pop
        fillSwitcher(current: current, devices: [current])
        DispatchQueue.global(qos: .utility).async {
            let list = adb.devices()
            DispatchQueue.main.async { self.known = list; self.fillSwitcher(current: current, devices: list) }
        }
        let holder = NSView(frame: NSRect(x: 0, y: 0, width: 206, height: 28))
        pop.frame.origin = NSPoint(x: 0, y: 2)
        holder.addSubview(pop)
        let vc = NSTitlebarAccessoryViewController()
        vc.view = holder
        vc.layoutAttribute = .trailing
        return vc
    }

    private func fillSwitcher(current: Device, devices: [Device]) {
        guard let pop = devicePopup else { return }
        pop.removeAllItems()
        for d in devices {
            pop.addItem(withTitle: d.name)
            pop.lastItem?.representedObject = d.serial
            pop.lastItem?.image = NSImage(systemSymbolName: d.wireless ? "wifi" : "cable.connector",
                                          accessibilityDescription: nil)
        }
        pop.menu?.addItem(.separator())
        pop.addItem(withTitle: "Accueil…")
        pop.lastItem?.representedObject = "home"
        pop.selectItem(withTitle: current.name)
    }

    @objc private func switcherPicked(_ pop: NSPopUpButton) {
        guard let id = pop.selectedItem?.representedObject as? String else { return }
        switchTo(id)
    }

    @objc private func deviceMenuPicked(_ item: NSMenuItem) {
        guard let id = item.representedObject as? String else { return }
        switchTo(id)
    }

    private func switchTo(_ id: String) {
        if id == "home" { close(reason: nil); return }
        guard id != session?.device.serial, let adb = session?.adb ?? home.adb ?? Adb(),
              let d = (known.isEmpty ? adb.devices() : known).first(where: { $0.serial == id }) else { return }
        Prefs.lastDevice = d.model
        close(reason: nil, showHome: false)
        // Laisser l'ancien téléphone rallumer son écran et fermer son bureau avant d'ouvrir le nouveau.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { self.open(adb, d) }
    }

    /// Les téléphones n'ont pas de raccourci clavier : sans cette réponse, AppKit remplirait ce
    /// menu (et lancerait adb sur le fil principal) à chaque raccourci ⌘ tapé.
    func menuHasKeyEquivalent(_ menu: NSMenu, for event: NSEvent,
                              target: AutoreleasingUnsafeMutablePointer<AnyObject?>,
                              action: UnsafeMutablePointer<Selector?>) -> Bool {
        false
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        guard menu === deviceMenu else { return }
        menu.removeAllItems()
        // Adb de l'accueil : il garde les détails déjà lus (pas de dumpsys à chaque ouverture).
        let adb = session?.adb ?? home.adb ?? Adb()
        known = adb?.devices() ?? []
        for d in known {
            let i = menu.addItem(withTitle: d.name, action: #selector(deviceMenuPicked(_:)), keyEquivalent: "")
            i.target = self
            i.representedObject = d.serial
            i.state = d.serial == session?.device.serial ? .on : .off
        }
        if known.isEmpty { menu.addItem(withTitle: "Aucun téléphone", action: nil, keyEquivalent: "") }
    }

    // MARK: Menus

    @objc private func changeDevice() { close(reason: nil) }

    @objc private func pickFps(_ item: NSMenuItem) {
        Prefs.fps = item.tag
        session?.setFps(item.tag)
        refreshMenu()
    }

    @objc private func pickScale(_ item: NSMenuItem) {
        Prefs.renderScale = CGFloat(item.tag) / 100
        if let v = view { let t = v.wantedSize(); session?.resize(t.w, t.h, t.dpi) }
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
        scaleItems.forEach { $0.state = abs(CGFloat($0.tag) / 100 - Prefs.renderScale) < 0.01 ? .on : .off }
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
        deviceMenu.delegate = self
        let phone = st.addItem(withTitle: "Téléphone", action: nil, keyEquivalent: "")
        phone.submenu = deviceMenu
        let change = st.addItem(withTitle: "Retour à l'accueil", action: #selector(changeDevice), keyEquivalent: "n")
        change.target = self
        st.addItem(.separator())
        let scaleMenu = NSMenu(title: "Rendu du téléphone")
        for (t, pct) in [("Natif (100 %)", 100), ("Équilibré (75 %)", 75), ("Performance (60 %)", 60)] {
            let i = scaleMenu.addItem(withTitle: t, action: #selector(pickScale(_:)), keyEquivalent: "")
            i.tag = pct
            i.target = self
            scaleItems.append(i)
        }
        let scaleItem = st.addItem(withTitle: "Rendu du téléphone (super résolution)", action: nil, keyEquivalent: "")
        scaleItem.submenu = scaleMenu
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
