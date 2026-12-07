import Foundation

/// Réglages de la Station, gardés entre deux lancements.
enum Prefs {
    private static let d = UserDefaults.standard

    /// Images par seconde demandées (le téléphone plafonne à ce qu'il tient).
    static var fps: Int {
        get { d.object(forKey: "fps") as? Int ?? 60 }
        set { d.set(newValue, forKey: "fps") }
    }

    /// 0 = Économie (720p max), 1 = Net (1080p max).
    static var quality: Int {
        get { d.object(forKey: "quality") as? Int ?? 1 }
        set { d.set(newValue, forKey: "quality") }
    }

    /// Éteindre l'écran du téléphone pendant la Station (économise la batterie).
    static var panelOff: Bool {
        get { d.object(forKey: "panelOff") as? Bool ?? true }
        set { d.set(newValue, forKey: "panelOff") }
    }

    /// Part des pixels calculés par le téléphone : 1 = natif, 0,75 = équilibré, 0,6 = performance.
    /// Le Mac agrandit et affûte le reste (super résolution).
    static var renderScale: CGFloat {
        get { d.object(forKey: "renderScale") as? Double ?? 0.75 }
        set { d.set(Double(newValue), forKey: "renderScale") }
    }

    /// Profil Station : téléphone plus réactif et bridage thermique un peu plus tardif.
    static var boost: Bool {
        get { d.object(forKey: "boost") as? Bool ?? true }
        set { d.set(newValue, forKey: "boost") }
    }

    /// Session en plein écran (bien plus léger pour macOS sur ce Mac). Mémorisé.
    static var fullscreen: Bool {
        get { d.object(forKey: "fullscreen") as? Bool ?? true }
        set { d.set(newValue, forKey: "fullscreen") }
    }

    static var showStats: Bool {
        get { d.bool(forKey: "showStats") }
        set { d.set(newValue, forKey: "showStats") }
    }

    /// Adresses « ip:port » des téléphones déjà associés en Wi‑Fi (reconnexion automatique).
    static var knownAddrs: [String] {
        get { d.stringArray(forKey: "knownAddrs") ?? [] }
        set { d.set(newValue, forKey: "knownAddrs") }
    }

    static func remember(_ addr: String) {
        var list = knownAddrs.filter { $0 != addr }
        list.insert(addr, at: 0)
        knownAddrs = Array(list.prefix(10))
    }

    static var lastDevice: String? {
        get { d.string(forKey: "lastDevice") }
        set { d.set(newValue, forKey: "lastDevice") }
    }

    /// Largeur maximale envoyée par le téléphone selon la qualité.
    static var maxWidth: CGFloat { quality == 0 ? 1280 : 1920 }
}
