// Outil de test : se connecte au serveur Station, rejoue un script de commandes
// (lu sur stdin) et enregistre des captures PNG de l'écran virtuel.
//   click x y | rclick x y | move x y | drag x1 y1 x2 y2 | text "…" | key code [meta]
//   scroll x y v | wait s | snap fichier.png | resize w h dpi
import Foundation
import VideoToolbox
import CoreImage
import ImageIO
import UniformTypeIdentifiers

let env = ProcessInfo.processInfo.environment
let port = Int(env["PORT"] ?? "27183")!
let host = env["HOST"] ?? "127.0.0.1"
guard let v = Socket(port: port, host: host) else { fatalError("pas de vidéo") }
if let t = env["TOKEN"] { v.write(Data(t.utf8)) }
Thread.sleep(forTimeInterval: 0.15)
guard let c = Socket(port: port, host: host) else { fatalError("pas de commandes") }
if let t = env["TOKEN"] { c.write(Data(t.utf8)) }

let lock = NSLock()
var frames = 0
var arrivals: [(Double, Int64)] = []   // (heure de réception, pts du téléphone en µs)
var recording = false
var last: CVImageBuffer?
var session: VTDecompressionSession?
let video = Video()

func makeSession(_ f: CMVideoFormatDescription) {
    var cb = VTDecompressionOutputCallbackRecord(decompressionOutputCallback: { _, _, status, _, img, _, _ in
        if status == noErr, let img { lock.lock(); last = img; lock.unlock() }
        else { FileHandle.standardError.write("décodage \(status)\n".data(using: .utf8)!) }
    }, decompressionOutputRefCon: nil)
    let attrs = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA] as CFDictionary
    let r = VTDecompressionSessionCreate(allocator: nil, formatDescription: f, decoderSpecification: nil,
                                 imageBufferAttributes: attrs, outputCallback: &cb, decompressionSessionOut: &session)
    if r != noErr { FileHandle.standardError.write("session \(r)\n".data(using: .utf8)!) }
}

Thread.detachNewThread {
    while let head = v.read(13) {
        let size = Int(head.be(9, UInt32.self))
        guard let body = v.read(size) else { break }
        if head[0] == 4 || head[0] == 5 {
            print(head[0] == 4 ? "infos" : "presse-papiers", String(decoding: body, as: UTF8.self))
            continue
        }
        if head[0] == 0 || head[0] == 2 {
            lock.lock(); frames += 1
            if recording { arrivals.append((CFAbsoluteTimeGetCurrent(), head.be(1, Int64.self))) }
            lock.unlock()
        }
        if head[0] == 1 {
            if video.config(body), let f = video.format { makeSession(f) }
        } else if head[0] != 3, let s = video.sample(body), let session {
            let st = VTDecompressionSessionDecodeFrame(session, sampleBuffer: s, flags: [], frameRefcon: nil, infoFlagsOut: nil)
            if st != noErr { FileHandle.standardError.write("decode \(st)\n".data(using: .utf8)!) }
        }
    }
    FileHandle.standardError.write("vidéo fermée\n".data(using: .utf8)!)
    exit(0)
}

func send(_ m: Msg) { c.write(m.data) }
func mouse(_ a: UInt8, _ x: Int32, _ y: Int32, _ b: Int32) {
    var m = Msg(1); m.u8(a); m.i32(x); m.i32(y); m.i32(b); send(m)
}

func snap(_ path: String) {
    lock.lock(); let img = last; lock.unlock()
    guard let img else { print("pas d'image"); return }
    let ci = CIImage(cvImageBuffer: img)
    let ctx = CIContext()
    guard let cg = ctx.createCGImage(ci, from: ci.extent),
          let dst = CGImageDestinationCreateWithURL(URL(fileURLWithPath: path) as CFURL,
                                                    UTType.png.identifier as CFString, 1, nil) else { return }
    CGImageDestinationAddImage(dst, cg, nil)
    CGImageDestinationFinalize(dst)
    print("capture", path)
}

Thread.sleep(forTimeInterval: 1.0)
while let line = readLine() {
    let p = line.split(separator: " ").map(String.init)
    guard let cmd = p.first else { continue }
    let n = p.dropFirst().compactMap { Int32($0) }
    switch cmd {
    case "click", "rclick":
        let b: Int32 = cmd == "click" ? 1 : 2
        mouse(2, n[0], n[1], 0); usleep(40_000)
        mouse(0, n[0], n[1], b); usleep(80_000)
        mouse(1, n[0], n[1], 0)
    case "move": mouse(2, n[0], n[1], 0)
    case "drag":
        mouse(0, n[0], n[1], 1)
        for i in 1...12 {
            let t = Float(i) / 12
            mouse(2, n[0] + Int32(Float(n[2] - n[0]) * t), n[1] + Int32(Float(n[3] - n[1]) * t), 1)
            usleep(25_000)
        }
        mouse(1, n[2], n[3], 0)
    case "text":
        var m = Msg(4); m.bytes(Data(line.dropFirst(5).utf8)); send(m)
    case "key":
        var d = Msg(3); d.u8(0); d.i32(n[0]); d.i32(n.count > 1 ? n[1] : 0); send(d)
        var u = Msg(3); u.u8(1); u.i32(n[0]); u.i32(n.count > 1 ? n[1] : 0); send(u)
    case "scroll":
        var m = Msg(2); m.i32(n[0]); m.i32(n[1]); m.f32(0); m.f32(Float(n[2])); send(m)
    case "resize":
        var m = Msg(5); m.i32(n[0]); m.i32(n[1]); m.i32(n[2]); send(m)
    case "fps": // fps x1 y1 x2 y2 secondes : glisse une fenêtre et compte les images reçues
        lock.lock(); frames = 0; lock.unlock()
        let t0 = Date()
        mouse(0, n[0], n[1], 1)
        var i: Int32 = 0
        while Date().timeIntervalSince(t0) < Double(n[4]) {
            i += 1
            let t = Float(i % 120) / 120
            let k = t < 0.5 ? t * 2 : (1 - t) * 2
            mouse(2, n[0] + Int32(Float(n[2] - n[0]) * k), n[1] + Int32(Float(n[3] - n[1]) * k), 1)
            usleep(4_000)
        }
        mouse(1, n[0], n[1], 0)
        lock.lock(); let f = frames; lock.unlock()
        print(String(format: "images/s : %.1f", Double(f) / Date().timeIntervalSince(t0)))
    case "fpsscroll": // fpsscroll x y secondes : fait défiler et compte les images reçues
        lock.lock(); frames = 0; lock.unlock()
        let t0 = Date()
        var dir: Float = -1, i = 0
        while Date().timeIntervalSince(t0) < Double(n[2]) {
            var m = Msg(2); m.i32(n[0]); m.i32(n[1]); m.f32(0); m.f32(dir * 0.6); send(m)
            i += 1
            if i % 60 == 0 { dir = -dir }
            usleep(12_000)
        }
        lock.lock(); let f = frames; lock.unlock()
        print(String(format: "images/s : %.1f", Double(f) / Date().timeIntervalSince(t0)))
    case "jitter": // jitter x y secondes : défile et mesure la régularité (téléphone vs réception)
        lock.lock(); arrivals = []; recording = true; lock.unlock()
        let t0 = Date()
        var dir: Float = -1, i = 0
        while Date().timeIntervalSince(t0) < Double(n[2]) {
            var m = Msg(2); m.i32(n[0]); m.i32(n[1]); m.f32(0); m.f32(dir * 0.6); send(m)
            i += 1
            if i % 60 == 0 { dir = -dir }
            usleep(12_000)
        }
        lock.lock(); recording = false; let a = arrivals; lock.unlock()
        func stats(_ v: [Double]) -> String {
            guard !v.isEmpty else { return "-" }
            let s = v.sorted()
            let mean = v.reduce(0, +) / Double(v.count)
            let p95 = s[min(s.count - 1, Int(Double(s.count) * 0.95))]
            let gaps = v.filter { $0 > 50 }.count
            return String(format: "moy %.1f ms, p95 %.1f ms, max %.1f ms, trous >50 ms : %d", mean, p95, s.last!, gaps)
        }
        var net: [Double] = [], enc: [Double] = []
        for k in 1..<max(1, a.count) {
            net.append((a[k].0 - a[k - 1].0) * 1000)
            enc.append(Double(a[k].1 - a[k - 1].1) / 1000)
        }
        print(String(format: "images : %d (%.1f i/s)", a.count, Double(a.count) / Double(n[2])))
        print("téléphone : " + stats(enc))
        print("réception : " + stats(net))
    case "clip":
        var m = Msg(6); m.bytes(Data(line.dropFirst(5).utf8)); send(m)
    case "panel":
        var m = Msg(7); m.u8(n[0] == 1 ? 1 : 0); send(m)
    case "rate":
        var m = Msg(8); m.i32(n[0]); send(m)
    case "wait": Thread.sleep(forTimeInterval: Double(p[1]) ?? 1)
    case "snap": Thread.sleep(forTimeInterval: 0.3); snap(p[1])
    default: print("?", line)
    }
}
