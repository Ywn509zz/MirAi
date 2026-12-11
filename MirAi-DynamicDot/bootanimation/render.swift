// Animation de démarrage MirAi : le logo (deux rubans de lumière) redessiné en vectoriel puis animé.
//   render <dossier de sortie> <taille en px> [video.mp4 <taille vidéo>]
// Produit part0 (apparition, une fois), part1 (respiration, en boucle pendant le démarrage),
// part2 (fin : le logo se resserre en un point lumineux) et desc.txt, au format bootanimation.zip d'Android.
// Avec video.mp4 : un aperçu pour le site (apparition, deux respirations, fin).
import AppKit
import AVFoundation
import CoreImage

let args = CommandLine.arguments
let outDir = args[1]
let S = Int(args[2])!
let videoPath = args.count > 3 ? args[3] : nil
let videoSize = args.count > 4 ? Int(args[4])! : 720
let fps = 30

// ---------------------------------------------------------------- forme du logo

struct P { var x: Double; var y: Double }
func lerp(_ a: Double, _ b: Double, _ t: Double) -> Double { a + (b - a) * t }
func clamp(_ v: Double, _ a: Double = 0, _ b: Double = 1) -> Double { min(max(v, a), b) }
func smooth(_ t: Double) -> Double { let x = clamp(t); return x * x * (3 - 2 * x) }
func easeOut(_ t: Double) -> Double { 1 - pow(1 - clamp(t), 3) }
func easeInOut(_ t: Double) -> Double { let x = clamp(t); return x < 0.5 ? 4 * x * x * x : 1 - pow(-2 * x + 2, 3) / 2 }

/// Un ruban : il part d'un bout arrondi à gauche, passe par le haut et finit en pointe fine à droite,
/// en s'éloignant un peu du centre (spirale). L'autre ruban est le même, tourné d'un demi-tour.
func ribbonPoint(_ t: Double, side: Double) -> P {
    let th = (205.0 - 200.0 * t) * .pi / 180          // de 205° à 5°, par le haut
    let r = 0.26 + 0.74 * pow(t, 0.85)                 // part près du centre et s'en éloigne (spirale)
    // épais vers le premier tiers, effilé jusqu'à une pointe fine ; départ arrondi près du centre
    let w = 0.84 * pow(max(t, 0), 0.35) * pow(1 - t, 0.9) * 0.36 / 0.476 + 0.045 * pow(1 - t, 3)
    let rr = side > 0 ? r + w * 0.62 : r - w * 0.38
    // étiré en largeur comme le logo d'origine
    return P(x: rr * cos(th) * 1.32, y: rr * sin(th) * 0.84)
}

/// Contour du ruban entre t0 et t1 (pour le tracé progressif), tourné de rot radians.
func ribbonPath(t0: Double, t1: Double, rot: Double, scale: Double, cx: Double, cy: Double) -> CGPath {
    let path = CGMutablePath()
    let n = 140
    func tr(_ p: P) -> CGPoint {
        let x = p.x * cos(rot) - p.y * sin(rot), y = p.x * sin(rot) + p.y * cos(rot)
        return CGPoint(x: cx + x * scale, y: cy + y * scale)
    }
    for i in 0...n { let t = lerp(t0, t1, Double(i) / Double(n)); let q = tr(ribbonPoint(t, side: 1)); i == 0 ? path.move(to: q) : path.addLine(to: q) }
    for i in stride(from: n, through: 0, by: -1) { let t = lerp(t0, t1, Double(i) / Double(n)); path.addLine(to: tr(ribbonPoint(t, side: -1))) }
    path.closeSubpath()
    return path
}

// ---------------------------------------------------------------- rendu d'une image

let ci = CIContext(options: [.useSoftwareRenderer: false])
let space = CGColorSpace(name: CGColorSpace.sRGB)!

struct Frame {
    var reveal = 1.0     // part du ruban tracée (apparition)
    var rot = 0.0        // rotation du logo
    var scale = 1.0      // taille du logo (fin : se resserre)
    var glow = 1.0       // intensité du halo
    var sheen = -1.0     // position du reflet le long du ruban (-1 : aucun)
    var logoAlpha = 1.0
    var dot = 0.0        // rayon du point final (part de la taille)
    var dotAlpha = 0.0
}

func ctx(_ size: Int) -> CGContext {
    let c = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.setShouldAntialias(true); c.interpolationQuality = .high
    return c
}

let deep = CGColor(srgbRed: 0.22, green: 0.40, blue: 0.95, alpha: 1)
let light = CGColor(srgbRed: 0.80, green: 0.87, blue: 1.00, alpha: 1)
let violet = CGColor(srgbRed: 0.45, green: 0.56, blue: 1.00, alpha: 1)

/// Les deux rubans (sans halo), sur fond transparent.
func drawLogo(_ f: Frame, size: Int) -> CGImage {
    let c = ctx(size)
    let s = Double(size), cx = s / 2, cy = s / 2, R = s * 0.30 * f.scale
    for k in 0..<2 {
        let rot = f.rot + Double(k) * .pi
        let t0 = 1 - f.reveal
        guard f.reveal > 0.002 else { continue }
        let path = ribbonPath(t0: t0, t1: 1, rot: rot, scale: R, cx: cx, cy: cy)
        c.saveGState(); c.addPath(path); c.clip()
        // dégradé de la queue (bleu profond) vers la pointe (bleu clair)
        let a = ribbonPoint(0.02, side: 0), b = ribbonPoint(0.97, side: 0)
        func tr(_ p: P) -> CGPoint {
            let x = p.x * cos(rot) - p.y * sin(rot), y = p.x * sin(rot) + p.y * cos(rot)
            return CGPoint(x: cx + x * R, y: cy + y * R)
        }
        let g = CGGradient(colorsSpace: space, colors: [deep, violet, light] as CFArray, locations: [0, 0.45, 1])!
        c.setAlpha(0.74 * f.logoAlpha)
        c.drawLinearGradient(g, start: tr(a), end: tr(b), options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
        // reflet qui glisse le long du ruban (respiration)
        if f.sheen >= 0 {
            for j in -10...10 {
                let u = f.sheen + Double(j) * 0.012
                guard u > t0 + 0.01, u < 0.99 else { continue }
                let a = 0.10 * exp(-pow(Double(j) / 5.0, 2))
                let band = ribbonPath(t0: u - 0.006, t1: u + 0.006, rot: rot, scale: R, cx: cx, cy: cy)
                c.addPath(band); c.setFillColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: a * f.logoAlpha)); c.fillPath()
            }
        }
        c.restoreGState()
        // liseré lumineux sur le bord extérieur
        c.addPath(path)
        c.setStrokeColor(CGColor(srgbRed: 0.88, green: 0.92, blue: 1, alpha: 0.75 * f.logoAlpha)); c.setLineWidth(max(1.2, s / 420))
        c.strokePath()
    }
    // point final (le logo s'est resserré en un point, comme le Dynamic Dot)
    if f.dotAlpha > 0.001 && f.dot > 0 {
        let r = s * f.dot
        let g = CGGradient(colorsSpace: space, colors: [CGColor(srgbRed: 0.95, green: 0.97, blue: 1, alpha: f.dotAlpha), CGColor(srgbRed: 0.45, green: 0.55, blue: 1, alpha: f.dotAlpha), CGColor(srgbRed: 0.3, green: 0.4, blue: 1, alpha: 0)] as CFArray, locations: [0, 0.45, 1])!
        c.drawRadialGradient(g, startCenter: CGPoint(x: cx, y: cy), startRadius: 0, endCenter: CGPoint(x: cx, y: cy), endRadius: r, options: [])
    }
    return c.makeImage()!
}

/// Image complète : fond noir, halo flou bleu sous les rubans.
func render(_ f: Frame, size: Int) -> CGImage {
    let logo = CIImage(cgImage: drawLogo(f, size: size))
    let blurR = Double(size) * 0.028
    let halo = logo.clampedToExtent().applyingGaussianBlur(sigma: blurR).cropped(to: logo.extent)
        .applyingFilter("CIColorMatrix", parameters: [
            "inputRVector": CIVector(x: 0.45, y: 0, z: 0, w: 0), "inputGVector": CIVector(x: 0, y: 0.6, z: 0, w: 0),
            "inputBVector": CIVector(x: 0, y: 0, z: 1.0, w: 0), "inputAVector": CIVector(x: 0, y: 0, z: 0, w: 1.25 * f.glow)])
    let wide = logo.clampedToExtent().applyingGaussianBlur(sigma: blurR * 3).cropped(to: logo.extent)
        .applyingFilter("CIColorMatrix", parameters: ["inputAVector": CIVector(x: 0, y: 0, z: 0, w: 0.55 * f.glow)])
    let black = CIImage(color: CIColor(red: 0, green: 0, blue: 0)).cropped(to: logo.extent)
    let out = logo.composited(over: halo.composited(over: wide.composited(over: black)))
    return ci.createCGImage(out, from: logo.extent, format: .RGBA8, colorSpace: space)!
}

// ---------------------------------------------------------------- les trois parties

let introN = 30, loopN = 48, endN = 24
func intro(_ i: Int) -> Frame {
    let p = Double(i) / Double(introN - 1)
    var f = Frame()
    f.reveal = easeOut(p / 0.8)
    f.rot = -0.55 * (1 - easeOut(p))           // les rubans s'enroulent jusqu'à leur place
    f.scale = 0.92 + 0.08 * easeOut(p)
    f.glow = 0.25 + 0.75 * smooth((p - 0.45) / 0.55)  // le halo s'allume une fois les rubans en place
    return f
}
func loop(_ i: Int) -> Frame {
    let p = Double(i) / Double(loopN)          // boucle parfaite : la dernière image rejoint la première
    var f = Frame()
    f.glow = 0.78 + 0.22 * cos(2 * .pi * p)    // respiration
    f.scale = 1 + 0.012 * cos(2 * .pi * p)
    f.sheen = p < 0.85 ? easeInOut(p / 0.85) : -1  // un reflet traverse les rubans
    return f
}
func ending(_ i: Int) -> Frame {
    let p = Double(i) / Double(endN - 1)
    var f = Frame()
    let k = easeInOut(p / 0.6)
    f.scale = 1 - 0.97 * k
    f.rot = 1.6 * k
    f.logoAlpha = 1 - smooth((p - 0.35) / 0.25)
    f.glow = 1 + 0.6 * k
    // le point : apparaît, rebondit un peu, puis s'efface
    let q = clamp((p - 0.45) / 0.55)
    let bounce = q < 0.4 ? easeOut(q / 0.4) * 1.25 : 1.25 - 0.25 * easeOut((q - 0.4) / 0.3)
    f.dot = 0.035 * bounce
    f.dotAlpha = smooth(q / 0.15) * (1 - smooth((q - 0.7) / 0.3))
    return f
}

func savePNG(_ img: CGImage, _ path: String) {
    let rep = NSBitmapImageRep(cgImage: img)
    try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: path))
}

/// Hauteur gardée pour Android : le logo et son halo, centrés ; Android remplit le reste en noir.
let cropH = Int((Double(S) * 0.74).rounded() / 2) * 2
/// Image d'Android : sans transparence (fond noir opaque, un quart de poids en moins) et recadrée en hauteur.
func saveFrame(_ img: CGImage, _ path: String) {
    let c = CGContext(data: nil, width: S, height: cropH, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    c.draw(img, in: CGRect(x: 0, y: -(S - cropH) / 2, width: S, height: S))
    savePNG(c.makeImage()!, path)
}

let fm = FileManager.default
for (name, n, fn) in [("part0", introN, intro), ("part1", loopN, loop), ("part2", endN, ending)] as [(String, Int, (Int) -> Frame)] {
    let dir = "\(outDir)/\(name)"
    try? fm.removeItem(atPath: dir); try! fm.createDirectory(atPath: dir, withIntermediateDirectories: true)
    for i in 0..<n { saveFrame(render(fn(i), size: S), String(format: "%@/%05d.png", dir, i)) }
}
// p : joue une fois ; p 0 : boucle jusqu'à la fin du démarrage ; c : joué jusqu'au bout même si le système est prêt
try! "\(S) \(cropH) \(fps)\np 1 0 part0\np 0 0 part1\nc 1 0 part2\n".write(toFile: "\(outDir)/desc.txt", atomically: true, encoding: .utf8)
print("images : \(introN + loopN + endN) à \(S)×\(cropH)")

// ---------------------------------------------------------------- aperçu vidéo pour le site

if let vp = videoPath {
    let url = URL(fileURLWithPath: vp); try? fm.removeItem(at: url)
    let w = try! AVAssetWriter(outputURL: url, fileType: .mp4)
    let input = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: videoSize, AVVideoHeightKey: videoSize,
        AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 1_400_000, AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel]])
    let ad = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey as String: videoSize, kCVPixelBufferHeightKey as String: videoSize])
    w.add(input); w.shouldOptimizeForNetworkUse = true; w.startWriting(); w.startSession(atSourceTime: .zero)
    var frames: [Frame] = (0..<12).map { _ in var f = Frame(); f.reveal = 0; f.glow = 0; return f }  // un peu de noir au début
    frames += (0..<introN).map(intro) + (0..<loopN * 2).map { loop($0 % loopN) } + (0..<endN).map(ending)
    frames += (0..<15).map { _ in var f = Frame(); f.reveal = 0; f.glow = 0; return f }
    for (i, f) in frames.enumerated() {
        let img = render(f, size: videoSize)
        var pb: CVPixelBuffer?; CVPixelBufferPoolCreatePixelBuffer(nil, ad.pixelBufferPool!, &pb)
        CVPixelBufferLockBaseAddress(pb!, [])
        let c = CGContext(data: CVPixelBufferGetBaseAddress(pb!), width: videoSize, height: videoSize, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(pb!), space: space, bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)!
        c.draw(img, in: CGRect(x: 0, y: 0, width: videoSize, height: videoSize))
        CVPixelBufferUnlockBaseAddress(pb!, [])
        while !input.isReadyForMoreMediaData { usleep(2000) }
        ad.append(pb!, withPresentationTime: CMTime(value: CMTimeValue(i), timescale: CMTimeScale(fps)))
    }
    input.markAsFinished()
    let sem = DispatchSemaphore(value: 0); w.finishWriting { sem.signal() }; sem.wait()
    print("vidéo : \(frames.count) images, \(w.status == .completed ? "ok" : "erreur \(String(describing: w.error))")")
    // affiche (poster) : une image de la respiration
    savePNG(render(loop(0), size: videoSize), vp.replacingOccurrences(of: ".mp4", with: "-poster.png"))
}
