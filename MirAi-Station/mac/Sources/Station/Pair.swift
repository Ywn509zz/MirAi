import AppKit

/// « Associer un téléphone » : débogage sans fil d'Android (code à 6 chiffres), sans ligne de commande.
/// Associe, connecte, passe le téléphone sur un port fixe (5555) et le retient pour la suite.
final class PairController: NSObject {
    private let adb: Adb
    private let sheet: NSWindow
    private let addr = NSTextField()
    private let code = NSTextField()
    private let conn = NSTextField()
    private let status = label("", 12, .medium, Palette.lilac)
    private let go = NSButton(title: "Associer", target: nil, action: nil)
    var onPaired: (() -> Void)?

    init(adb: Adb) {
        self.adb = adb
        sheet = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 460, height: 430),
                         styleMask: [.titled], backing: .buffered, defer: false)
        super.init()
        sheet.appearance = NSAppearance(named: .darkAqua)
        build()
    }

    func present(over parent: NSWindow) {
        status.stringValue = ""
        go.isEnabled = true
        parent.beginSheet(sheet)
        sheet.makeFirstResponder(addr)
    }

    private func field(_ f: NSTextField, _ placeholder: String) -> NSTextField {
        f.placeholderString = placeholder
        f.font = .monospacedSystemFont(ofSize: 14, weight: .regular)
        f.bezelStyle = .roundedBezel
        f.translatesAutoresizingMaskIntoConstraints = false
        f.widthAnchor.constraint(equalToConstant: 380).isActive = true
        return f
    }

    private func build() {
        let root = GlowView(frame: sheet.contentRect(forFrameRect: sheet.frame))
        sheet.contentView = root
        let title = label("Associer un téléphone en Wi‑Fi", 18, .semibold, Palette.text)
        let help = label("Sur le téléphone : Options pour les développeurs → Débogage sans fil → « Associer l'appareil avec un code d'association ».",
                         12.5, .regular, Palette.muted)
        help.lineBreakMode = .byWordWrapping
        help.maximumNumberOfLines = 3
        help.preferredMaxLayoutWidth = 380
        status.lineBreakMode = .byWordWrapping
        status.maximumNumberOfLines = 3
        status.preferredMaxLayoutWidth = 380

        let cancel = NSButton(title: "Fermer", target: self, action: #selector(close))
        cancel.bezelStyle = .rounded
        cancel.keyEquivalent = "\u{1b}"
        go.bezelStyle = .rounded
        go.bezelColor = Palette.lilac
        go.keyEquivalent = "\r"
        go.target = self
        go.action = #selector(pair)
        let buttons = NSStackView(views: [NSView(), cancel, go])

        let stack = NSStackView(views: [
            title, help,
            label("Adresse IP et port d'association", 12.5, .medium, Palette.text), field(addr, "ex. 172.20.10.6:37145"),
            label("Code d'association (6 chiffres)", 12.5, .medium, Palette.text), field(code, "123456"),
            label("Adresse IP et port de l'écran Débogage sans fil (facultatif)", 12.5, .medium, Palette.text), field(conn, "ex. 172.20.10.6:41987"),
            status, buttons,
        ])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 8
        stack.setCustomSpacing(16, after: help)
        stack.setCustomSpacing(16, after: status)
        stack.translatesAutoresizingMaskIntoConstraints = false
        root.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 40),
            stack.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -40),
            stack.topAnchor.constraint(equalTo: root.topAnchor, constant: 28),
            buttons.widthAnchor.constraint(equalTo: stack.widthAnchor),
        ])
    }

    @objc private func close() {
        sheet.sheetParent?.endSheet(sheet)
    }

    @objc private func pair() {
        let a = addr.stringValue.trimmingCharacters(in: .whitespaces)
        let c = code.stringValue.trimmingCharacters(in: .whitespaces)
        let k = conn.stringValue.trimmingCharacters(in: .whitespaces)
        guard a.contains(":"), c.count >= 6 else {
            status.stringValue = "Renseignez l'adresse (ex. 172.20.10.6:37145) et le code à 6 chiffres."
            return
        }
        go.isEnabled = false
        status.stringValue = "Association en cours…"
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            let result = adb.pairAndKeep(address: a, code: c, connectAddress: k.isEmpty ? nil : k)
            DispatchQueue.main.async {
                self.status.stringValue = result.message
                self.go.isEnabled = true
                if result.ok {
                    self.code.stringValue = ""
                    self.onPaired?()
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) { self.close() }
                }
            }
        }
    }
}

extension Adb {
    /// Associe le téléphone, s'y connecte, le passe sur le port fixe 5555 et retient l'adresse.
    func pairAndKeep(address: String, code: String, connectAddress: String?) -> (ok: Bool, message: String) {
        let out = run(["pair", address, code])
        guard out.contains("Successfully paired") else {
            return (false, "Association refusée : vérifiez le code et l'adresse (ils changent à chaque ouverture).")
        }
        let ip = String(address.split(separator: ":").first ?? "")
        var target = connectAddress
        if target == nil {
            // Le Mac trouve en général le téléphone tout seul sur le réseau (mDNS)
            for _ in 0..<6 where target == nil {
                Thread.sleep(forTimeInterval: 1.5)
                for line in run(["mdns", "services"]).split(separator: "\n")
                where line.contains("_adb-tls-connect") && line.contains(ip + ":") {
                    target = line.split(whereSeparator: { $0 == " " || $0 == "\t" }).last.map(String.init)
                }
            }
        }
        guard let t = target else {
            return (false, "Associé ! Indiquez maintenant l'« Adresse IP et port » de l'écran Débogage sans fil, puis réessayez.")
        }
        guard run(["connect", t]).contains("connected to") else {
            return (false, "Associé, mais la connexion a échoué. Le téléphone est-il sur le même Wi‑Fi ?")
        }
        run(["-s", t, "tcpip", "5555"])
        Thread.sleep(forTimeInterval: 3)
        let fixed = ip + ":5555"
        let keep = run(["connect", fixed]).contains("connected to") ? fixed : t
        Prefs.remember(keep)
        return (true, "Téléphone associé et connecté (\(keep)).")
    }

    /// Se reconnecte aux téléphones déjà vus (adresses retenues), au plus toutes les 20 s.
    func reconnectKnown() {
        struct Last { static var at = Date.distantPast }
        guard Date().timeIntervalSince(Last.at) > 20 else { return }
        Last.at = Date()
        let listed = run(["devices"])
        for a in Prefs.knownAddrs where !listed.contains(a) {
            run(["connect", a])
        }
    }
}
