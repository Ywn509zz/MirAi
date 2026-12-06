import Foundation

/// Un téléphone vu par adb.
struct Device {
    let serial: String
    let model: String
}

/// Pilote adb : liste les téléphones, envoie et lance le serveur Station.
final class Adb {
    let path: String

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
        try? p.run()
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        return String(decoding: data, as: UTF8.self)
    }

    /// Téléphones prêts, un seul par modèle (adb Wi‑Fi liste parfois le même deux fois).
    func devices() -> [Device] {
        var seen = Set<String>()
        var out: [Device] = []
        for line in run(["devices", "-l"]).split(separator: "\n").dropFirst() {
            let parts = line.split(separator: " ", omittingEmptySubsequences: true)
            guard parts.count >= 2, parts[1] == "device" else { continue }
            let serial = String(parts[0])
            if serial.hasPrefix("emulator-") { continue }
            let model = parts.first(where: { $0.hasPrefix("model:") })
                .map { String($0.dropFirst(6)).replacingOccurrences(of: "_", with: " ") } ?? serial
            if seen.insert(model).inserted {
                out.append(Device(serial: serial, model: model))
            }
        }
        return out
    }

    /// Envoie le serveur, ouvre le tunnel et le lance. Rend le process adb du serveur.
    func startServer(on d: Device, jar: URL, port: Int, width: Int, height: Int, dpi: Int,
                     onLog: @escaping (String) -> Void) throws -> Process {
        let remote = "/data/local/tmp/mirai-station.jar"
        run(["-s", d.serial, "shell", "pkill -f com.mirai.station.Server"])
        run(["-s", d.serial, "push", jar.path, remote])
        run(["-s", d.serial, "forward", "tcp:\(port)", "localabstract:mirai_station"])

        let p = Process()
        p.executableURL = URL(fileURLWithPath: path)
        p.arguments = ["-s", d.serial, "shell",
                       "CLASSPATH=\(remote) app_process / com.mirai.station.Server \(width) \(height) \(dpi)"]
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = pipe
        pipe.fileHandleForReading.readabilityHandler = { h in
            let s = String(decoding: h.availableData, as: UTF8.self)
            for line in s.split(separator: "\n") { onLog(String(line)) }
        }
        try p.run()
        return p
    }
}
