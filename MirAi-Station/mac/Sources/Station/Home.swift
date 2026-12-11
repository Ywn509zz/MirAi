import AppKit

/// Couleurs MirAi (les mêmes que le site).
enum Palette {
    static let night = NSColor(red: 0.012, green: 0.016, blue: 0.10, alpha: 1)
    static let abyss = NSColor(red: 0.03, green: 0.04, blue: 0.24, alpha: 1)
    static let lilac = NSColor(red: 0.85, green: 0.55, blue: 1.0, alpha: 1)
    static let text = NSColor(red: 0.95, green: 0.96, blue: 1.0, alpha: 1)
    static let muted = NSColor(red: 0.86, green: 0.89, blue: 1.0, alpha: 0.62)
    static let card = NSColor(white: 1, alpha: 0.06)
    static let line = NSColor(red: 0.86, green: 0.89, blue: 1.0, alpha: 0.14)
}

/// Fond de la fenêtre d'accueil : nuit MirAi avec une lueur lilas.
final class GlowView: NSView {
    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        let g = CAGradientLayer()
        g.colors = [Palette.night.cgColor, Palette.abyss.cgColor, Palette.night.cgColor]
        g.startPoint = CGPoint(x: 0, y: 1)
        g.endPoint = CGPoint(x: 1, y: 0)
        layer = g
        let glow = CAGradientLayer()
        glow.type = .radial
        glow.colors = [Palette.lilac.withAlphaComponent(0.28).cgColor, NSColor.clear.cgColor]
        glow.startPoint = CGPoint(x: 0.5, y: 0.5)
        glow.endPoint = CGPoint(x: 1, y: 1)
        glow.frame = CGRect(x: 380, y: 260, width: 560, height: 420)
        glow.name = "glow"
        g.addSublayer(glow)
    }
    required init?(coder: NSCoder) { fatalError() }
    override func layout() {
        super.layout()
        layer?.sublayers?.first(where: { $0.name == "glow" })?.frame =
            CGRect(x: bounds.width * 0.45, y: bounds.height * 0.35, width: 560, height: 420)
    }
}

/// Une carte téléphone dans la liste.
final class DeviceRow: NSControl {
    let device: Device
    var selected = false { didSet { refresh() } }
    var onPick: (() -> Void)?
    var onOpen: (() -> Void)?
    private var hover = false { didSet { refresh() } }

    init(_ d: Device) {
        device = d
        super.init(frame: .zero)
        wantsLayer = true
        layer?.cornerRadius = 14
        layer?.borderWidth = 1
        translatesAutoresizingMaskIntoConstraints = false
        heightAnchor.constraint(equalToConstant: 62).isActive = true

        let icon = NSImageView(image: NSImage(systemSymbolName: "iphone", accessibilityDescription: nil) ?? NSImage())
        icon.symbolConfiguration = .init(pointSize: 22, weight: .regular)
        icon.contentTintColor = Palette.lilac
        let name = label(d.name, 15, .semibold, Palette.text)
        var parts: [String] = []
        if !d.android.isEmpty { parts.append("Android \(d.android)") }
        parts.append(d.wireless ? "Wi‑Fi local" : "Câble USB")
        parts.append("écran \(d.refresh) Hz")
        let detail = label(parts.joined(separator: "  ·  "), 12, .regular, Palette.muted)
        let texts = NSStackView(views: [name, detail])
        texts.orientation = .vertical
        texts.alignment = .leading
        texts.spacing = 3
        let link = NSImageView(image: NSImage(systemSymbolName: d.wireless ? "wifi" : "cable.connector",
                                              accessibilityDescription: nil) ?? NSImage())
        link.contentTintColor = Palette.muted
        let row = NSStackView(views: [icon, texts, NSView(), link])
        row.orientation = .horizontal
        row.spacing = 14
        row.edgeInsets = NSEdgeInsets(top: 0, left: 16, bottom: 0, right: 18)
        row.translatesAutoresizingMaskIntoConstraints = false
        addSubview(row)
        NSLayoutConstraint.activate([
            row.leadingAnchor.constraint(equalTo: leadingAnchor),
            row.trailingAnchor.constraint(equalTo: trailingAnchor),
            row.topAnchor.constraint(equalTo: topAnchor),
            row.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseEnteredAndExited, .activeAlways, .inVisibleRect],
                                       owner: self))
        refresh()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func refresh() {
        layer?.backgroundColor = (selected ? Palette.lilac.withAlphaComponent(0.16)
                                  : hover ? NSColor(white: 1, alpha: 0.09) : Palette.card).cgColor
        layer?.borderColor = (selected ? Palette.lilac.withAlphaComponent(0.7) : Palette.line).cgColor
    }

    override func mouseEntered(with event: NSEvent) { hover = true }
    override func mouseExited(with event: NSEvent) { hover = false }
    override func mouseDown(with event: NSEvent) {
        if event.clickCount == 2 { onOpen?() } else { onPick?() }
    }
}

func label(_ s: String, _ size: CGFloat, _ weight: NSFont.Weight, _ color: NSColor) -> NSTextField {
    let l = NSTextField(labelWithString: s)
    l.font = .systemFont(ofSize: size, weight: weight)
    l.textColor = color
    l.lineBreakMode = .byTruncatingTail
    return l
}

/// Fenêtre d'accueil : choisir le téléphone et la qualité, puis se connecter.
final class HomeController: NSObject {
    let window: NSWindow
    let adb: Adb?
    private let list = NSStackView()
    private let empty = label("", 13, .regular, Palette.muted)
    private let fps = NSSegmentedControl(labels: ["60", "90", "120", "144"], trackingMode: .selectOne,
                                         target: nil, action: nil)
    private let fpsNote = label("", 12, .regular, Palette.muted)
    private let quality = NSSegmentedControl(labels: ["Économie", "Net"], trackingMode: .selectOne,
                                             target: nil, action: nil)
    private let render = NSSegmentedControl(labels: ["Natif", "Équilibré", "Performance"], trackingMode: .selectOne,
                                            target: nil, action: nil)
    private let panel = NSSwitch()
    private let boost = NSSwitch()
    private let connect = NSButton(title: "Se connecter", target: nil, action: nil)
    private let message = label("", 12, .medium, Palette.lilac)
    private var devices: [Device] = []
    private var rows: [DeviceRow] = []
    private var picked: Device?
    private var timer: Timer?
    private var refreshing = false, refreshAgain = false   // fil principal
    var onConnect: ((Adb, Device) -> Void)?
    private var pairer: PairController?

    override init() {
        adb = Adb()
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 640, height: 720),
                          styleMask: [.titled, .closable, .miniaturizable, .fullSizeContentView],
                          backing: .buffered, defer: false)
        super.init()
        window.title = "MirAi Station"
        window.isReleasedWhenClosed = false
        window.titlebarAppearsTransparent = true
        window.titleVisibility = .hidden
        window.appearance = NSAppearance(named: .darkAqua)
        window.isMovableByWindowBackground = true
        build()
        window.center()
        // Liste relue dès que l'accueil redevient visible (le minuteur ne tourne pas pour rien
        // pendant qu'il est fermé, réduit ou l'app masquée).
        let nc = NotificationCenter.default
        nc.addObserver(self, selector: #selector(cameBack), name: NSWindow.didDeminiaturizeNotification, object: window)
        nc.addObserver(self, selector: #selector(cameBack), name: NSApplication.didUnhideNotification, object: nil)
    }

    @objc private func cameBack() {
        if timer?.isValid == true && window.isVisible { refreshDevices() }
    }

    private func build() {
        let root = GlowView(frame: window.contentRect(forFrameRect: window.frame))
        window.contentView = root

        let logo = NSImageView()
        if let url = Bundle.main.url(forResource: "logo", withExtension: "png") {
            logo.image = NSImage(contentsOf: url)
        }
        logo.wantsLayer = true
        logo.layer?.cornerRadius = 12
        logo.layer?.masksToBounds = true
        logo.widthAnchor.constraint(equalToConstant: 48).isActive = true
        logo.heightAnchor.constraint(equalToConstant: 48).isActive = true
        let title = label("MirAi Station", 26, .semibold, Palette.text)
        let subtitle = label("Votre téléphone devient un ordinateur. Tout passe en direct, sans internet.",
                             13, .regular, Palette.muted)
        let titles = NSStackView(views: [title, subtitle])
        titles.orientation = .vertical
        titles.alignment = .leading
        titles.spacing = 4
        let header = NSStackView(views: [logo, titles])
        header.spacing = 16

        list.orientation = .vertical
        list.spacing = 10
        list.alignment = .width

        fps.target = self; fps.action = #selector(fpsChanged)
        fps.selectedSegment = [60, 90, 120, 144].firstIndex(of: Prefs.fps) ?? 0
        quality.target = self; quality.action = #selector(qualityChanged)
        quality.selectedSegment = Prefs.quality
        render.target = self; render.action = #selector(renderChanged)
        render.selectedSegment = Prefs.renderScale > 0.9 ? 0 : Prefs.renderScale > 0.7 ? 1 : 2
        panel.state = Prefs.panelOff ? .on : .off
        panel.target = self; panel.action = #selector(panelChanged)
        boost.state = Prefs.boost ? .on : .off
        boost.target = self; boost.action = #selector(boostChanged)

        let settings = NSGridView(views: [
            [label("Fluidité", 13, .medium, Palette.text), fps],
            [NSGridCell.emptyContentView, fpsNote],
            [label("Netteté", 13, .medium, Palette.text), quality],
            [label("Rendu du téléphone", 13, .medium, Palette.text), render],
            [NSGridCell.emptyContentView, label("Le téléphone calcule moins de pixels, le Mac agrandit et affûte l'image.",
                                                12, .regular, Palette.muted)],
            [label("Écran du téléphone éteint", 13, .medium, Palette.text), panel],
            [NSGridCell.emptyContentView, label("Économise la batterie. Le téléphone reste verrouillé.",
                                                12, .regular, Palette.muted)],
            [label("Boost Station", 13, .medium, Palette.text), boost],
            [NSGridCell.emptyContentView, label("Le téléphone se bride un peu plus tard en chauffant, pendant la Station seulement.",
                                                12, .regular, Palette.muted)],
        ])
        settings.rowSpacing = 10
        settings.columnSpacing = 18
        settings.column(at: 0).xPlacement = .leading
        settings.row(at: 1).topPadding = -4
        settings.row(at: 4).topPadding = -4
        settings.row(at: 6).topPadding = -4
        settings.row(at: 8).topPadding = -4

        connect.bezelStyle = .rounded
        connect.controlSize = .large
        connect.keyEquivalent = "\r"
        connect.bezelColor = Palette.lilac
        connect.target = self
        connect.action = #selector(connectPressed)

        let footer = NSStackView(views: [message, NSView(), connect])
        let stack = NSStackView(views: [
            header,
            phonesHeader(), list, empty,
            section("Réglages"), settings,
            NSView(), footer,
        ])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 14
        stack.setCustomSpacing(30, after: header)
        stack.setCustomSpacing(24, after: empty)
        stack.translatesAutoresizingMaskIntoConstraints = false
        root.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 40),
            stack.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -40),
            stack.topAnchor.constraint(equalTo: root.topAnchor, constant: 56),
            stack.bottomAnchor.constraint(equalTo: root.bottomAnchor, constant: -32),
            list.widthAnchor.constraint(equalTo: stack.widthAnchor),
            footer.widthAnchor.constraint(equalTo: stack.widthAnchor),
        ])
        updateFpsNote()
    }

    /// « Téléphones » + lien « Associer un téléphone » à droite.
    private func phonesHeader() -> NSView {
        let link = NSButton(title: "+  Associer un téléphone", target: self, action: #selector(pairPressed))
        link.isBordered = false
        link.attributedTitle = NSAttributedString(string: "+  Associer un téléphone", attributes: [
            .font: NSFont.systemFont(ofSize: 12.5, weight: .semibold), .foregroundColor: Palette.lilac])
        let row = NSStackView(views: [section("Téléphones"), NSView(), link])
        row.translatesAutoresizingMaskIntoConstraints = false
        row.widthAnchor.constraint(equalToConstant: 560).isActive = true
        return row
    }

    @objc private func pairPressed() {
        guard let adb else { return }
        if pairer == nil {
            pairer = PairController(adb: adb)
            pairer?.onPaired = { [weak self] in self?.refreshDevices() }
        }
        pairer?.present(over: window)
    }

    private func section(_ s: String) -> NSTextField {
        label(s, 12, .semibold, Palette.muted)
    }

    func show(message text: String? = nil) {
        message.stringValue = text ?? ""
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        refreshDevices()
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 2.5, repeats: true) { [weak self] _ in
            guard let self, self.window.isVisible, !self.window.isMiniaturized else { return }
            self.refreshDevices()
        }
    }

    func hide() {
        timer?.invalidate()
        window.orderOut(nil)
    }

    private func refreshDevices() {
        guard let adb else {
            empty.stringValue = "adb introuvable. Installez les outils Android (platform-tools)."
            connect.isEnabled = false
            return
        }
        // Une seule lecture à la fois (adb connect peut être lent) ; une demande arrivée pendant
        // la lecture en relance une juste après.
        if refreshing { refreshAgain = true; return }
        refreshing = true
        DispatchQueue.global(qos: .utility).async {
            let found = adb.devices()
            DispatchQueue.main.async {
                self.refreshing = false
                self.render(found)
                if self.refreshAgain { self.refreshAgain = false; self.refreshDevices() }
            }
        }
    }

    private func render(_ found: [Device]) {
        if found == devices && !rows.isEmpty { return }
        devices = found
        rows.forEach { $0.removeFromSuperview() }
        rows = found.map { d in
            let r = DeviceRow(d)
            r.onPick = { [weak self] in self?.pick(d) }
            r.onOpen = { [weak self] in self?.pick(d); self?.connectPressed() }
            list.addArrangedSubview(r)
            return r
        }
        if picked == nil || !found.contains(where: { $0.serial == picked?.serial }) {
            picked = found.first(where: { $0.model == Prefs.lastDevice }) ?? found.first
        }
        rows.forEach { $0.selected = $0.device.serial == picked?.serial }
        empty.isHidden = !found.isEmpty
        empty.stringValue = "Aucun téléphone trouvé. Branchez-le en USB, ou activez le débogage sans fil "
            + "sur le même réseau que le Mac (le partage de connexion du téléphone suffit)."
        empty.lineBreakMode = .byWordWrapping
        empty.maximumNumberOfLines = 3
        empty.preferredMaxLayoutWidth = 560
        connect.isEnabled = picked != nil
        updateFpsNote()
    }

    private func pick(_ d: Device) {
        picked = d
        rows.forEach { $0.selected = $0.device.serial == d.serial }
        updateFpsNote()
    }

    private func updateFpsNote() {
        guard let d = picked else { fpsNote.stringValue = "Images par seconde envoyées au Mac."; return }
        let want = [60, 90, 120, 144][max(0, fps.selectedSegment)]
        fpsNote.stringValue = want > d.refresh
            ? "\(d.name) affiche jusqu'à \(d.refresh) i/s : la Station s'y limitera."
            : "\(d.name) peut tenir \(want) i/s."
    }

    @objc private func fpsChanged() { Prefs.fps = [60, 90, 120, 144][fps.selectedSegment]; updateFpsNote() }
    @objc private func qualityChanged() { Prefs.quality = quality.selectedSegment }
    @objc private func renderChanged() { Prefs.renderScale = [1, 0.75, 0.6][render.selectedSegment] }
    @objc private func boostChanged() { Prefs.boost = boost.state == .on }
    @objc private func panelChanged() { Prefs.panelOff = panel.state == .on }

    @objc private func connectPressed() {
        guard let adb, let d = picked else { return }
        Prefs.lastDevice = d.model
        onConnect?(adb, d)
    }
}
