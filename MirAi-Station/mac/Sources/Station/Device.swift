import Foundation

/// Un téléphone vu par adb.
struct Device: Equatable {
    let serial: String
    let model: String
    var name: String
    var android: String = ""
    var refresh: Int = 60

    /// Liaison directe : câble USB, ou réseau local (débogage sans fil). Jamais internet.
    var wireless: Bool { serial.contains(":") || serial.contains("._adb-tls-connect.") }
}

/// Pilote adb : liste les téléphones, envoie et lance le serveur Station.
final class Adb {
    let path: String
    private var details: [String: Device] = [:]
    private let lock = NSLock()

    init?() {
        let candidates = [
            ProcessInfo.processInfo.environment["ADB"],
            ProcessInfo.processInfo.environment["ANDROID_HOME"].map { $0 + "/platform-tools/adb" },
            NSHomeDirectory() + "/Library/Android/sdk/platform-tools/adb",
            "/opt/homebrew/bin/adb",
            "/usr/local/bin/adb",
        ].compactMap { $0 }
        guard let p = candidates.first(where: { FileManager.default.isExecutableFile(atPath: $0) }) else {
            return nil
        }
        path = p
    }

    @discardableResult
    func run(_ args: [String]) -> String {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: path)
        p.arguments = args
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = pipe
        p.standardInput = FileHandle.nullDevice
        // Lancement raté : le bout écriture du tube resterait ouvert ici et la lecture bloquerait.
        guard (try? p.run()) != nil else { return "" }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        return String(decoding: data, as: UTF8.self)
    }

    private static let knownModels = [
        "SM G930F": "Galaxy S7", "SM G935F": "Galaxy S7 edge", "SM A525F": "Galaxy A52",
    ]

    /// Téléphones prêts, un seul par modèle (adb Wi‑Fi liste parfois le même deux fois).
    /// Les détails (nom, version, fréquence d'écran) sont lus une fois puis gardés.
    func devices() -> [Device] {
        reconnectKnown()
        var seen = Set<String>()
        var out: [Device] = []
        let lines = run(["devices", "-l"]).split(separator: "\n").dropFirst()
        // Préférer USB, puis une adresse IP, puis le nom mDNS.
        let sorted = lines.sorted { a, b in rank(String(a)) < rank(String(b)) }
        for line in sorted {
            guard let range = line.range(of: " device ") ?? line.range(of: "\tdevice") else { continue }
            let serial = line[..<range.lowerBound].trimmingCharacters(in: .whitespaces)
            if serial.hasPrefix("emulator-") { continue }
            let model = line.split(separator: " ").first(where: { $0.hasPrefix("model:") })
                .map { String($0.dropFirst(6)).replacingOccurrences(of: "_", with: " ") } ?? serial
            guard seen.insert(model).inserted else { continue }
            if serial.contains(":") && !serial.contains("._adb-tls-connect.") && !Prefs.knownAddrs.contains(serial) {
                Prefs.remember(serial)
            }
            out.append(detail(serial: serial, model: model))
        }
        return out
    }

    private func rank(_ line: String) -> Int {
        if line.contains("._adb-tls-connect.") { return 2 }
        if line.split(separator: " ").first?.contains(":") == true { return 1 }
        return 0
    }

    private func detail(serial: String, model: String) -> Device {
        lock.lock()
        if let d = details[serial] { lock.unlock(); return d }
        lock.unlock()
        let out = run(["-s", serial, "shell",
                       "settings get global device_name; getprop ro.build.version.release; " +
                       "dumpsys display | grep -o -E '(refreshRate=|renderFrameRate )[0-9.]+' | head -40"])
            .split(separator: "\n").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        var name = out.first ?? ""
        // Nom donné par l'utilisateur, sinon nom commercial (« SM-G930F » → « Galaxy S7 »).
        if name.isEmpty || name == "null" || name.replacingOccurrences(of: "-", with: " ") == model {
            name = Adb.knownModels[model] ?? model
        }
        var d = Device(serial: serial, model: model, name: name)
        if out.count > 1 { d.android = out[1] }
        let rates = out.dropFirst(2).compactMap { line in
            Double(line.split(whereSeparator: { $0 == "=" || $0 == " " }).last ?? "")
        }
        if let hz = rates.max() {
            // 59,x Hz s'affiche 60 Hz, comme dans les réglages du téléphone.
            d.refresh = [60, 90, 120, 144].first(where: { abs(Double($0) - hz) < 1.5 }) ?? Int(hz.rounded())
        }
        lock.lock(); details[serial] = d; lock.unlock()
        return d
    }

    /// Envoie le serveur, ouvre le tunnel et le lance. Rend le process adb du serveur.
    func startServer(on d: Device, jar: URL, port: Int, args: [String],
                     onLog: @escaping (String) -> Void) throws -> Process {
        let remote = "/data/local/tmp/mirai-station.jar"
        run(["-s", d.serial, "shell", "pkill -f com.mirai.station.Server"])
        run(["-s", d.serial, "push", jar.path, remote])

        let p = Process()
        p.executableURL = URL(fileURLWithPath: path)
        p.arguments = ["-s", d.serial, "shell",
                       "CLASSPATH=\(remote) app_process / com.mirai.station.Server " + args.joined(separator: " ")]
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = pipe
        p.standardInput = FileHandle.nullDevice
        pipe.fileHandleForReading.readabilityHandler = { h in
            let data = h.availableData
            // Fin du flux (serveur arrêté) : sinon le gestionnaire est rappelé en boucle à vide.
            if data.isEmpty { h.readabilityHandler = nil; return }
            let s = String(decoding: data, as: UTF8.self)
            for line in s.split(separator: "\n") { onLog(String(line)) }
        }
        try p.run()
        return p
    }
}
