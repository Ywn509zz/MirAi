import AppKit
import QuartzCore

/// La fenêtre du bureau : affiche la vidéo et renvoie souris et clavier au téléphone.
final class StationView: NSView {
    weak var session: Session?
    /// Décodage + super résolution sur le GPU du Mac.
    let display = Upscaler()
    private let status = NSTextField(labelWithString: "")
    private let stats = NSTextField(labelWithString: "")
    private var resizeWork: DispatchWorkItem?
    private var buttons: Int32 = 0

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.backgroundColor = NSColor(red: 0.03, green: 0.02, blue: 0.08, alpha: 1).cgColor
        display.frame = bounds
        layer?.addSublayer(display)

        status.font = .systemFont(ofSize: 15, weight: .medium)
        status.textColor = NSColor(white: 1, alpha: 0.75)
        status.alignment = .center
        status.translatesAutoresizingMaskIntoConstraints = false
        addSubview(status)
        stats.font = .monospacedDigitSystemFont(ofSize: 11, weight: .medium)
        stats.textColor = NSColor(white: 1, alpha: 0.9)
        stats.wantsLayer = true
        stats.drawsBackground = false
        stats.layer?.backgroundColor = NSColor(red: 0.07, green: 0.06, blue: 0.19, alpha: 0.72).cgColor
        stats.layer?.cornerRadius = 8
        stats.translatesAutoresizingMaskIntoConstraints = false
        stats.isHidden = true
        addSubview(stats)
        NSLayoutConstraint.activate([
            status.centerXAnchor.constraint(equalTo: centerXAnchor),
            status.centerYAnchor.constraint(equalTo: centerYAnchor),
            stats.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -12),
            stats.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -12),
        ])
    }

    func showStats(_ on: Bool) {
        stats.isHidden = !on
        stats.layer?.isHidden = !on
    }

    func updateStats(fps: Int, max: Int, mbps: Double) {
        let link = session?.linkKind == "direct" ? "Wi‑Fi direct" : "adb"
        stats.stringValue = String(format: "  %d i/s  (max %d)  ·  %.1f Mb/s  ·  tampon %.0f ms  ·  %@  ",
                                   fps, max, mbps, display.bufferDelay * 1000, link)
    }

    required init?(coder: NSCoder) { fatalError() }

    override var acceptsFirstResponder: Bool { true }
    override var isFlipped: Bool { true }

    func setStatus(_ s: String?) {
        status.stringValue = s ?? ""
        status.isHidden = s == nil
        // Une fois la vidéo là, plus aucun calque par-dessus : macOS n'a qu'une surface à afficher.
        layer?.backgroundColor = s == nil ? nil : NSColor(red: 0.03, green: 0.02, blue: 0.08, alpha: 1).cgColor
    }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        display.frame = bounds
        CATransaction.commit()
    }

    // MARK: Taille

    /// Taille en pixels à demander au téléphone, et sa densité.
    /// 1 point Mac ≈ 1 dp Android ; plafonné à 1920 px de large pour l'encodeur.
    /// Taille rendue par le téléphone : celle de la fenêtre × « Rendu » (le Mac agrandit le reste).
    func wantedSize() -> (w: Int, h: Int, dpi: Int) {
        let scale = window?.backingScaleFactor ?? 1
        var w = bounds.width * scale * Prefs.renderScale, h = bounds.height * scale * Prefs.renderScale
        let cap = Prefs.maxWidth
        if w > cap { h = h * cap / w; w = cap }
        let dpi = Int((160 * w / bounds.width).rounded())
        return (Int(w), Int(h), dpi)
    }

    // Fenêtre réduite ou entièrement cachée : la vidéo n'est plus dessinée (décodage maintenu),
    // la dernière image s'affiche dès que la fenêtre redevient visible.
    private var occlusionObserver: NSObjectProtocol?

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if let o = occlusionObserver { NotificationCenter.default.removeObserver(o); occlusionObserver = nil }
        display.onScreen = true
        guard let w = window else { return }
        occlusionObserver = NotificationCenter.default.addObserver(
            forName: NSWindow.didChangeOcclusionStateNotification, object: w, queue: .main) { [weak self, weak w] _ in
            guard let self, let w else { return }
            let visible = w.occlusionState.contains(.visible)
            self.display.onScreen = visible
            if visible { self.display.setNeedsDisplay() }
        }
    }

    deinit {
        if let o = occlusionObserver { NotificationCenter.default.removeObserver(o) }
    }

    override func viewDidChangeBackingProperties() {
        super.viewDidChangeBackingProperties()
        display.contentsScale = window?.backingScaleFactor ?? 1
    }

    override func setFrameSize(_ newSize: NSSize) {
        super.setFrameSize(newSize)
        resizeWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, let s = self.session else { return }
            let t = self.wantedSize()
            s.resize(t.w, t.h, t.dpi)
        }
        resizeWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4, execute: work)
    }

    // MARK: Souris

    /// Point de la vue → pixel de l'écran du téléphone (la vidéo est centrée, proportions gardées).
    private func devicePoint(_ e: NSEvent) -> (Int32, Int32)? {
        guard let s = session, s.videoSize.width > 0 else { return nil }
        let p = convert(e.locationInWindow, from: nil)
        let vw = s.videoSize.width, vh = s.videoSize.height
        let k = min(bounds.width / vw, bounds.height / vh)
        let ox = (bounds.width - vw * k) / 2, oy = (bounds.height - vh * k) / 2
        let x = ((p.x - ox) / k).clamped(0, vw - 1)
        let y = ((p.y - oy) / k).clamped(0, vh - 1)
        return (Int32(x), Int32(y))
    }

    private func button(_ e: NSEvent) -> Int32 {
        switch e.type {
        case .rightMouseDown, .rightMouseUp: return 2           // BUTTON_SECONDARY
        case .otherMouseDown, .otherMouseUp: return 4           // BUTTON_TERTIARY
        default: return e.modifierFlags.contains(.control) ? 2 : 1
        }
    }

    private func press(_ e: NSEvent) {
        window?.makeFirstResponder(self)
        guard let (x, y) = devicePoint(e) else { return }
        buttons |= button(e)
        session?.mouse(0, x, y, buttons)
    }

    private func release(_ e: NSEvent) {
        guard let (x, y) = devicePoint(e) else { return }
        buttons &= ~button(e)
        if e.type == .leftMouseUp { buttons &= ~3 }
        session?.mouse(1, x, y, buttons)
    }

    private func move(_ e: NSEvent) {
        guard let (x, y) = devicePoint(e) else { return }
        session?.mouse(2, x, y, buttons)
    }

    override func mouseDown(with e: NSEvent) { press(e) }
    override func rightMouseDown(with e: NSEvent) { press(e) }
    override func otherMouseDown(with e: NSEvent) { press(e) }
    override func mouseUp(with e: NSEvent) { release(e) }
    override func rightMouseUp(with e: NSEvent) { release(e) }
    override func otherMouseUp(with e: NSEvent) { release(e) }
    override func mouseDragged(with e: NSEvent) { move(e) }
    override func rightMouseDragged(with e: NSEvent) { move(e) }
    override func otherMouseDragged(with e: NSEvent) { move(e) }
    override func mouseMoved(with e: NSEvent) { move(e) }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: bounds,
            options: [.mouseMoved, .activeInKeyWindow, .inVisibleRect], owner: self))
    }

    override func scrollWheel(with e: NSEvent) {
        guard let (x, y) = devicePoint(e) else { return }
        // Trackpad : deltas fins en points ; molette : crans.
        let k: CGFloat = e.hasPreciseScrollingDeltas ? 1 / 24 : 1
        let h = Float(-e.scrollingDeltaX * k), v = Float(e.scrollingDeltaY * k)
        if h == 0 && v == 0 { return }
        session?.scroll(x, y, h, v)
    }

    // MARK: Clavier

    /// Touches spéciales Mac (keyCode) → KeyEvent Android.
    private static let special: [UInt16: Int32] = [
        36: 66, 76: 66,          // Entrée
        51: 67, 117: 112,        // Effacer, Suppr
        48: 61,                  // Tab
        53: 4,                   // Échap → Retour
        123: 21, 124: 22, 125: 20, 126: 19,  // flèches
        115: 122, 119: 123, 116: 92, 121: 93, // Début, Fin, Page ↑, Page ↓
    ]

    private func meta(_ f: NSEvent.ModifierFlags) -> Int32 {
        var m: Int32 = 0
        if f.contains(.shift) { m |= 0x41 }                       // SHIFT_ON | SHIFT_LEFT_ON
        if f.contains(.option) { m |= 0x12 }                      // ALT_ON | ALT_LEFT_ON
        if f.contains(.command) || f.contains(.control) { m |= 0x3000 } // CTRL_ON | CTRL_LEFT_ON
        return m
    }

    override func keyDown(with e: NSEvent) { key(e, down: true) }
    override func keyUp(with e: NSEvent) { key(e, down: false) }

    // ⌘ + touche : laisser passer ⌘Q, ⌘W et ⌘M au Mac, le reste va au téléphone (⌘C → Ctrl+C…).
    override func performKeyEquivalent(with e: NSEvent) -> Bool {
        guard window?.firstResponder === self, e.type == .keyDown else { return false }
        let c = e.charactersIgnoringModifiers?.lowercased() ?? ""
        if e.modifierFlags.contains(.command) && ["q", "w", "m", "h", "n", "i"].contains(c) { return false }
        if e.modifierFlags.contains([.command, .control]) && c == "f" { return false }
        if e.modifierFlags.contains(.command) && c == "v" { session?.pushPasteboard() }
        key(e, down: true)
        key(e, down: false)
        return true
    }

    private func key(_ e: NSEvent, down: Bool) {
        guard let s = session else { return }
        let m = meta(e.modifierFlags)
        if let code = StationView.special[e.keyCode] {
            s.key(down ? 0 : 1, code, m)
            return
        }
        // Raccourcis : Ctrl/⌘ + lettre → KEYCODE_A…Z avec Ctrl.
        if m & 0x3000 != 0 {
            if let c = e.charactersIgnoringModifiers?.lowercased().unicodeScalars.first,
               c.value >= 97 && c.value <= 122 {
                s.key(down ? 0 : 1, 29 + Int32(c.value - 97), m)
            }
            return
        }
        // Texte : déjà composé par le Mac (AZERTY, accents, touches mortes).
        if down, let t = e.characters, !t.isEmpty,
           t.unicodeScalars.allSatisfy({ $0.value >= 32 && $0.value != 127 && !(0xF700...0xF8FF).contains($0.value) }) {
            s.text(t)
        }
    }
}

extension CGFloat {
    func clamped(_ lo: CGFloat, _ hi: CGFloat) -> CGFloat { Swift.min(Swift.max(self, lo), hi) }
}
