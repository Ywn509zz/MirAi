import AppKit
import CoreMedia
import CoreVideo
import OpenGL.GL3
import QuartzCore
import VideoToolbox

/// « Super résolution » MirAi, calculée par le GPU du Mac.
///
/// Le téléphone peut rendre son bureau avec moins de pixels (moins de travail pour lui) ;
/// le Mac décode la vidéo puis, sur sa carte graphique (OpenGL : ce Mac n'a pas Metal) :
///  1. agrandit l'image à la taille de la fenêtre (filtre Catmull-Rom, 9 lectures) ;
///  2. renforce les contours (RCAS, l'affûtage adaptatif d'AMD FidelityFX FSR 1)
///     pour redonner du détail sans halos.
private let debugOn = ProcessInfo.processInfo.environment["STATION_DEBUG"] != nil

/// Texte construit seulement en mode débogage (rien n'est formaté sinon).
func dbg(_ s: @autoclosure () -> String) {
    if debugOn {
        FileHandle.standardError.write(("[dbg] " + s() + "\n").data(using: .utf8)!)
    }
}

final class Upscaler: CAOpenGLLayer {
    /// Affûtage en « stops » FSR : 0 = maximum, 2 = léger.
    var sharpness: Float = 0.4

    private var session: VTDecompressionSession?
    private var format: CMVideoFormatDescription?
    private let frameLock = NSLock()
    private var pending: CVPixelBuffer?
    private var drawScheduled = false

    // Ressources OpenGL (créées dans le contexte de la couche)
    private var ready = false
    private var glContext: CGLContextObj?
    private var cache: CVOpenGLTextureCache?
    private var vao: GLuint = 0
    private var upProgram: GLuint = 0, sharpProgram: GLuint = 0
    // Emplacements des paramètres des shaders (lus une fois après l'édition des liens)
    private var upSrc: GLint = 0, upIn: GLint = 0, upOut: GLint = 0
    private var sharpSrc: GLint = 0, sharpOrigin: GLint = 0, sharpCon: GLint = 0
    private var fbo: GLuint = 0, fboTex: GLuint = 0
    private var fboSize = CGSize.zero
    private var current: CVOpenGLTexture?
    private var lastBuffer: CVPixelBuffer?
    // Mesures (STATION_DEBUG)
    private var nDrawn = 0, drawTime = 0.0, statT = CFAbsoluteTimeGetCurrent()
    private var drawStamps: [Double] = []

    /// Fenêtre visible (fil principal) : sinon on ne dessine pas, l'image en attente est gardée.
    var onScreen = true

    private var sleepObservers: [NSObjectProtocol] = []

    override init() {
        super.init()
        isAsynchronous = false
        isOpaque = true                 // rien à mélanger derrière : moins de travail pour macOS
        needsDisplayOnBoundsChange = true
        backgroundColor = NSColor(red: 0.03, green: 0.02, blue: 0.08, alpha: 1).cgColor
        // Écran du Mac en veille : l'horloge d'écran peut s'arrêter et ne plus vider la file.
        let nc = NSWorkspace.shared.notificationCenter
        sleepObservers = [
            nc.addObserver(forName: NSWorkspace.screensDidSleepNotification, object: nil, queue: nil) { [weak self] _ in
                guard let self else { return }
                self.frameLock.lock(); self.screensAsleep = true; self.queue.removeAll(); self.frameLock.unlock()
            },
            nc.addObserver(forName: NSWorkspace.screensDidWakeNotification, object: nil, queue: nil) { [weak self] _ in
                guard let self else { return }
                self.frameLock.lock(); self.screensAsleep = false; self.frameLock.unlock()
            },
        ]
    }
    override init(layer: Any) { super.init(layer: layer) }
    required init?(coder: NSCoder) { fatalError() }

    // MARK: Décodage (VideoToolbox)

    // MARK: Tampon de lecture
    //
    // Le Wi‑Fi livre les images par à-coups. Plutôt que d'afficher chaque image dès qu'elle
    // arrive, on l'affiche au rythme où le téléphone l'a produite (son horodatage), avec un
    // petit retard qui s'adapte aux à-coups mesurés (15 à 80 ms).

    private struct Frame { let pts: Double; let buffer: CVPixelBuffer }
    private var queue: [Frame] = []
    private var offsets: [Double] = []          // arrivée − horodatage téléphone, récents
    private var minOffset = Double.infinity
    private var delay = 0.03
    private var lastPts = -1.0
    private var link: CVDisplayLink?
    private var screensAsleep = false           // sous frameLock
    /// Écart maximal gardé dans la file entre la plus vieille et la plus récente image (s) :
    /// jamais atteint en marche normale (retard ≤ 80 ms), garde-fou si l'horloge d'écran s'arrête.
    private static let maxQueueSpan = 1.0

    private let sessionLock = NSLock()
    private var stopped = false

    /// Fin de session : le décodeur est arrêté et vidé avant que le moteur disparaisse,
    /// pour qu'aucune image ne soit livrée à un objet détruit.
    func shutdown() {
        if let link { CVDisplayLinkStop(link) }
        sessionLock.lock()
        stopped = true
        if let s = session {
            VTDecompressionSessionWaitForAsynchronousFrames(s)
            VTDecompressionSessionInvalidate(s)
        }
        session = nil
        sessionLock.unlock()
        frameLock.lock(); queue.removeAll(); pending = nil; frameLock.unlock()
    }

    deinit {
        if let link { CVDisplayLinkStop(link) }
        if let s = session { VTDecompressionSessionInvalidate(s) }
        sleepObservers.forEach { NSWorkspace.shared.notificationCenter.removeObserver($0) }
    }

    /// Image reçue du téléphone (pts en µs, horloge de l'encodeur).
    func decode(_ sample: CMSampleBuffer, pts: Int64) {
        sessionLock.lock(); defer { sessionLock.unlock() }
        guard !stopped else { return }
        let ptsSec = Double(pts) / 1e6
        let arrival = CACurrentMediaTime()
        frameLock.lock()
        if lastPts >= 0 && (ptsSec < lastPts || ptsSec - lastPts > 2) {
            // Encodeur relancé (nouvelle taille…) : on repart de zéro.
            offsets.removeAll(); queue.removeAll(); minOffset = .infinity
        }
        lastPts = ptsSec
        let off = arrival - ptsSec
        offsets.append(off)
        if offsets.count > 150 { offsets.removeFirst(offsets.count - 150) }
        // Retard visé : 90e centile des à-coups récents. Un seul tri (soustraire une constante
        // garde l'ordre : même valeur qu'en triant les écarts au minimum).
        let sorted = offsets.sorted()
        minOffset = sorted.first ?? off
        let p90 = sorted[min(sorted.count - 1, Int(Double(sorted.count) * 0.9))] - minOffset
        let target = min(0.08, max(0.025, p90 + 0.006))
        delay += (target - delay) * (target > delay ? 0.3 : 0.02)   // monte vite, redescend doucement
        frameLock.unlock()
        startLinkIfNeeded()
        decodeFrame(sample, pts: pts)
    }

    private func startLinkIfNeeded() {
        guard link == nil else { return }
        var l: CVDisplayLink?
        CVDisplayLinkCreateWithActiveCGDisplays(&l)
        guard let l else { return }
        CVDisplayLinkSetOutputHandler(l) { [weak self] _, _, _, _, _ in
            self?.tick()
            return kCVReturnSuccess
        }
        CVDisplayLinkStart(l)
        link = l
    }


    /// À chaque rafraîchissement de l'écran du Mac : l'image dont l'heure est venue.
    private func tick() {
        let now = CACurrentMediaTime()
        frameLock.lock()
        guard minOffset.isFinite, !queue.isEmpty else { frameLock.unlock(); return }
        let due = now - minOffset - delay
        // Une image par rafraîchissement, dans l'ordre : aucune image sautée tant qu'on suit.
        // On ne saute que si plus de deux images sont déjà en retard (rattrapage).
        let late = queue.prefix { $0.pts <= due }.count
        guard late > 0 else { frameLock.unlock(); return }
        let pick = late > 2 ? late - 2 : 0
        let frame = queue[pick]
        queue.removeFirst(pick + 1)
        frameLock.unlock()
        present(frame.buffer)
    }

    private func decodeFrame(_ sample: CMSampleBuffer, pts: Int64) {
        guard let f = CMSampleBufferGetFormatDescription(sample) else { return }
        if format == nil || !CMFormatDescriptionEqual(format!, otherFormatDescription: f) {
            if let s = session { VTDecompressionSessionInvalidate(s) }
            session = nil
            format = f
            let attrs: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
                kCVPixelBufferOpenGLCompatibilityKey: true,
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
            ]
            var cb = VTDecompressionOutputCallbackRecord(
                decompressionOutputCallback: { refcon, frameRef, status, _, image, _, _ in
                    if status != noErr { dbg("VT erreur \(status)") }
                    guard status == noErr, let image, let refcon else { return }
                    let pts = Double(Int(bitPattern: frameRef) - 1) / 1e6
                    Unmanaged<Upscaler>.fromOpaque(refcon).takeUnretainedValue().decoded(image, pts: pts)
                },
                decompressionOutputRefCon: Unmanaged.passUnretained(self).toOpaque())
            VTDecompressionSessionCreate(allocator: nil, formatDescription: f, decoderSpecification: nil,
                                         imageBufferAttributes: attrs as CFDictionary,
                                         outputCallback: &cb, decompressionSessionOut: &session)
        }
        guard let session else { return }
        VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample,
                                          flags: [._EnableAsynchronousDecompression],
                                          frameRefcon: UnsafeMutableRawPointer(bitPattern: Int(pts) + 1),
                                          infoFlagsOut: nil)
    }

    /// Image décodée : rangée dans le tampon (ou affichée tout de suite sans horloge d'écran).
    private func decoded(_ buffer: CVPixelBuffer, pts: Double) {
        guard link != nil else { present(buffer); return }
        frameLock.lock()
        if !screensAsleep {
            queue.append(Frame(pts: pts, buffer: buffer))
            // Garde-fou : la file ne grossit pas sans fin si personne ne la vide.
            if let first = queue.first, pts - first.pts > Upscaler.maxQueueSpan {
                queue.removeAll { pts - $0.pts > Upscaler.maxQueueSpan }
            }
        }
        frameLock.unlock()
    }

    /// Image à afficher maintenant : on demande un dessin (un seul en attente).
    private func present(_ buffer: CVPixelBuffer) {
        frameLock.lock()
        pending = buffer
        let schedule = !drawScheduled
        drawScheduled = true
        frameLock.unlock()
        guard schedule else { return }
        // Le drapeau est levé dès l'arrivée sur le fil principal (et non dans draw) :
        // si macOS saute un dessin (fenêtre cachée…), la demande suivante repart quand même.
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.frameLock.lock(); self.drawScheduled = false; self.frameLock.unlock()
            // Fenêtre cachée : pas de dessin ; l'image reste en attente pour le retour.
            guard self.onScreen else { return }
            self.setNeedsDisplay()
        }
    }

    /// Retard actuel du tampon (pour les statistiques).
    var bufferDelay: Double { frameLock.lock(); defer { frameLock.unlock() }; return delay }

    // MARK: Contexte OpenGL 3.2

    override func copyCGLPixelFormat(forDisplayMask mask: UInt32) -> CGLPixelFormatObj {
        let attrs: [CGLPixelFormatAttribute] = [
            kCGLPFAOpenGLProfile, CGLPixelFormatAttribute(UInt32(kCGLOGLPVersion_3_2_Core.rawValue)),
            kCGLPFAAccelerated, kCGLPFADoubleBuffer,
            kCGLPFADisplayMask, CGLPixelFormatAttribute(mask),
            CGLPixelFormatAttribute(0),
        ]
        var pf: CGLPixelFormatObj?
        var n: GLint = 0
        CGLChoosePixelFormat(attrs, &pf, &n)
        if let pf { return pf }
        // Aucun rendu 3.2 accéléré pour cet écran : format par défaut plutôt qu'un plantage.
        FileHandle.standardError.write("[station] format OpenGL 3.2 indisponible pour cet écran\n".data(using: .utf8)!)
        return super.copyCGLPixelFormat(forDisplayMask: mask)
    }

    /// Contexte rendu par la couche : nos objets OpenGL lui appartenaient, à recréer au prochain dessin.
    override func releaseCGLContext(_ ctx: CGLContextObj) {
        if ctx == glContext { ready = false; glContext = nil }
        super.releaseCGLContext(ctx)
    }

    override func canDraw(inCGLContext ctx: CGLContextObj, pixelFormat pf: CGLPixelFormatObj,
                          forLayerTime t: CFTimeInterval, displayTime ts: UnsafePointer<CVTimeStamp>?) -> Bool { true }

    override func draw(inCGLContext ctx: CGLContextObj, pixelFormat pf: CGLPixelFormatObj,
                       forLayerTime t: CFTimeInterval, displayTime ts: UnsafePointer<CVTimeStamp>?) {
        // Mesures seulement en mode débogage (STATION_DEBUG).
        let t0 = debugOn ? CFAbsoluteTimeGetCurrent() : 0
        var newFrame = false
        defer {
            if debugOn {
                nDrawn += 1
                drawTime += CFAbsoluteTimeGetCurrent() - t0
                if newFrame { drawStamps.append(t0) }
                if t0 - statT >= 2 {
                    var iv: [Double] = []
                    for k in 1..<max(1, drawStamps.count) { iv.append((drawStamps[k] - drawStamps[k - 1]) * 1000) }
                    let sorted = iv.sorted()
                    let p95 = sorted.isEmpty ? 0 : sorted[min(sorted.count - 1, Int(Double(sorted.count) * 0.95))]
                    dbg(String(format: "affichées %d en 2 s, intervalle p95 %.1f ms, >25 ms : %d, >40 ms : %d, dessin %.1f ms",
                               drawStamps.count, p95, iv.filter { $0 > 25 }.count, iv.filter { $0 > 40 }.count,
                               drawTime / Double(max(1, nDrawn)) * 1000))
                    nDrawn = 0; drawTime = 0; statT = t0; drawStamps.removeAll()
                }
            }
        }
        CGLSetCurrentContext(ctx)
        // La couche dessine dans son propre framebuffer (pas le 0) : on le garde pour l'étape finale.
        var screen: GLint = 0
        glGetIntegerv(GLenum(GL_FRAMEBUFFER_BINDING), &screen)
        // Premier dessin, ou contexte recréé par la couche (autre écran, autre GPU) : objets à refaire.
        if !ready || ctx != glContext { setup(ctx, pf) }

        frameLock.lock()
        var buffer = pending
        pending = nil
        frameLock.unlock()
        newFrame = buffer != nil
        // Contexte neuf : la dernière image est rechargée (avant la 1re image, les deux sont nil).
        if buffer == nil && current == nil { buffer = lastBuffer }
        if let buffer { upload(buffer) }

        let scale = contentsScale
        let outW = GLsizei(bounds.width * scale), outH = GLsizei(bounds.height * scale)
        glViewport(0, 0, outW, outH)
        glClearColor(0.03, 0.02, 0.08, 1)
        glClear(GLbitfield(GL_COLOR_BUFFER_BIT))

        guard let tex = current, let src = lastBuffer else { super.draw(inCGLContext: ctx, pixelFormat: pf, forLayerTime: t, displayTime: ts); return }
        let inW = CGFloat(CVPixelBufferGetWidth(src)), inH = CGFloat(CVPixelBufferGetHeight(src))
        // Garder les proportions : zone de la vidéo dans la couche
        let k = min(CGFloat(outW) / inW, CGFloat(outH) / inH)
        let w = (inW * k).rounded(), h = (inH * k).rounded()
        let x = ((CGFloat(outW) - w) / 2).rounded(), y = ((CGFloat(outH) - h) / 2).rounded()

        // 1. Agrandissement vers une texture de la taille finale
        ensureFBO(Int(w), Int(h))
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), fbo)
        glViewport(0, 0, GLsizei(w), GLsizei(h))
        glUseProgram(upProgram)
        glActiveTexture(GLenum(GL_TEXTURE0))
        glBindTexture(CVOpenGLTextureGetTarget(tex), CVOpenGLTextureGetName(tex))
        glUniform1i(upSrc, 0)
        glUniform2f(upIn, GLfloat(inW), GLfloat(inH))
        glUniform2f(upOut, GLfloat(w), GLfloat(h))
        glBindVertexArray(vao)
        glDrawArrays(GLenum(GL_TRIANGLES), 0, 3)

        // 2. Affûtage RCAS vers l'écran
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), GLuint(screen))
        glViewport(GLint(x), GLint(y), GLsizei(w), GLsizei(h))
        glUseProgram(sharpProgram)
        glBindTexture(GLenum(GL_TEXTURE_RECTANGLE), fboTex)
        glUniform1i(sharpSrc, 0)
        glUniform2f(sharpOrigin, GLfloat(x), GLfloat(y))
        // Plus on agrandit, plus on affûte ; à 100 % (même taille), affûtage léger seulement.
        let stops = k > 1.05 ? sharpness : max(sharpness, 1.6)
        glUniform1f(sharpCon, exp2f(-stops))
        glDrawArrays(GLenum(GL_TRIANGLES), 0, 3)
        glFlush()
        if debugOn {
            let err = glGetError()
            if err != GLenum(GL_NO_ERROR) { dbg("GL erreur \(err) cible=\(CVOpenGLTextureGetTarget(tex)) fbo=\(glCheckFramebufferStatus(GLenum(GL_FRAMEBUFFER)))") }
        }
    }

    private func upload(_ buffer: CVPixelBuffer) {
        guard let cache else { return }
        var t: CVOpenGLTexture?
        CVOpenGLTextureCacheCreateTextureFromImage(nil, cache, buffer, nil, &t)
        guard let t else { return }
        let target = CVOpenGLTextureGetTarget(t)
        glBindTexture(target, CVOpenGLTextureGetName(t))
        glTexParameteri(target, GLenum(GL_TEXTURE_MIN_FILTER), GL_LINEAR)
        glTexParameteri(target, GLenum(GL_TEXTURE_MAG_FILTER), GL_LINEAR)
        glTexParameteri(target, GLenum(GL_TEXTURE_WRAP_S), GL_CLAMP_TO_EDGE)
        glTexParameteri(target, GLenum(GL_TEXTURE_WRAP_T), GL_CLAMP_TO_EDGE)
        current = t
        lastBuffer = buffer
        CVOpenGLTextureCacheFlush(cache, 0)
    }

    private func ensureFBO(_ w: Int, _ h: Int) {
        if fboSize == CGSize(width: w, height: h) && fbo != 0 { return }
        if fbo != 0 { glDeleteFramebuffers(1, &fbo); glDeleteTextures(1, &fboTex) }
        glGenTextures(1, &fboTex)
        glBindTexture(GLenum(GL_TEXTURE_RECTANGLE), fboTex)
        glTexImage2D(GLenum(GL_TEXTURE_RECTANGLE), 0, GL_RGBA8, GLsizei(w), GLsizei(h), 0,
                     GLenum(GL_BGRA), GLenum(GL_UNSIGNED_BYTE), nil)
        glTexParameteri(GLenum(GL_TEXTURE_RECTANGLE), GLenum(GL_TEXTURE_MIN_FILTER), GL_NEAREST)
        glTexParameteri(GLenum(GL_TEXTURE_RECTANGLE), GLenum(GL_TEXTURE_MAG_FILTER), GL_NEAREST)
        glGenFramebuffers(1, &fbo)
        var prev: GLint = 0
        glGetIntegerv(GLenum(GL_FRAMEBUFFER_BINDING), &prev)
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), fbo)
        glFramebufferTexture2D(GLenum(GL_FRAMEBUFFER), GLenum(GL_COLOR_ATTACHMENT0),
                               GLenum(GL_TEXTURE_RECTANGLE), fboTex, 0)
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), GLuint(prev))
        fboSize = CGSize(width: w, height: h)
    }

    // MARK: Shaders

    private static let vertex = """
    #version 150
    out vec2 uv;
    void main() {
        // Triangle qui couvre tout l'écran ; uv de 0 à 1
        vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
        uv = p;
        gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    }
    """

    /// Agrandissement Catmull-Rom en 9 lectures bilinéaires (net, sans marches d'escalier).
    private static let upscale = """
    #version 150
    uniform sampler2DRect src;
    uniform vec2 inSize;
    uniform vec2 outSize;
    in vec2 uv;
    out vec4 color;
    void main() {
        // La vidéo arrive à l'endroit ; OpenGL compte depuis le bas : on retourne en y.
        vec2 pos = vec2(uv.x, 1.0 - uv.y) * inSize;
        vec2 t1 = floor(pos - 0.5) + 0.5;
        vec2 f = pos - t1;
        vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
        vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
        vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
        vec2 w3 = f * f * (-0.5 + 0.5 * f);
        vec2 w12 = w1 + w2;
        vec2 t0 = t1 - 1.0;
        vec2 t3 = t1 + 2.0;
        vec2 t12 = t1 + w2 / w12;
        vec4 c = vec4(0.0);
        c += texture(src, vec2(t0.x,  t0.y))  * w0.x  * w0.y;
        c += texture(src, vec2(t12.x, t0.y))  * w12.x * w0.y;
        c += texture(src, vec2(t3.x,  t0.y))  * w3.x  * w0.y;
        c += texture(src, vec2(t0.x,  t12.y)) * w0.x  * w12.y;
        c += texture(src, vec2(t12.x, t12.y)) * w12.x * w12.y;
        c += texture(src, vec2(t3.x,  t12.y)) * w3.x  * w12.y;
        c += texture(src, vec2(t0.x,  t3.y))  * w0.x  * w3.y;
        c += texture(src, vec2(t12.x, t3.y))  * w12.x * w3.y;
        c += texture(src, vec2(t3.x,  t3.y))  * w3.x  * w3.y;
        color = vec4(clamp(c.rgb, 0.0, 1.0), 1.0);
    }
    """

    /// RCAS (FidelityFX FSR 1, AMD, licence MIT) : affûtage qui s'adapte au contraste local
    /// pour ne jamais dépasser les valeurs voisines (pas de halo ni de bruit amplifié).
    private static let sharpen = """
    #version 150
    uniform sampler2DRect src;
    uniform vec2 origin;
    uniform float con;
    out vec4 color;
    void main() {
        ivec2 p = ivec2(gl_FragCoord.xy - origin);
        vec3 b = texelFetch(src, p + ivec2(0, -1)).rgb;
        vec3 d = texelFetch(src, p + ivec2(-1, 0)).rgb;
        vec3 e = texelFetch(src, p).rgb;
        vec3 f = texelFetch(src, p + ivec2(1, 0)).rgb;
        vec3 h = texelFetch(src, p + ivec2(0, 1)).rgb;
        vec3 mn4 = min(min(b, d), min(f, h));
        vec3 mx4 = max(max(b, d), max(f, h));
        vec3 hitMin = mn4 / (4.0 * mx4 + 1e-5);
        vec3 hitMax = (1.0 - mx4) / (4.0 * mn4 - 4.0 - 1e-5);
        vec3 lobeRGB = max(-hitMin, hitMax);
        float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * con;
        vec3 c = (lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0);
        color = vec4(clamp(c, 0.0, 1.0), 1.0);
    }
    """

    private func compile(_ vs: String, _ fs: String) -> GLuint {
        func shader(_ type: Int32, _ src: String) -> GLuint {
            let s = glCreateShader(GLenum(type))
            src.withCString { p in
                var ptr: UnsafePointer<GLchar>? = p
                glShaderSource(s, 1, &ptr, nil)
            }
            glCompileShader(s)
            var ok: GLint = 0
            glGetShaderiv(s, GLenum(GL_COMPILE_STATUS), &ok)
            if ok == 0 {
                var log = [GLchar](repeating: 0, count: 2048)
                glGetShaderInfoLog(s, 2048, nil, &log)
                FileHandle.standardError.write("[station] shader : \(String(cString: log))\n".data(using: .utf8)!)
            }
            return s
        }
        let p = glCreateProgram()
        glAttachShader(p, shader(GL_VERTEX_SHADER, vs))
        glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs))
        glBindFragDataLocation(p, 0, "color")
        glLinkProgram(p)
        var ok: GLint = 0
        glGetProgramiv(p, GLenum(GL_LINK_STATUS), &ok)
        if ok == 0 {
            var log = [GLchar](repeating: 0, count: 2048)
            glGetProgramInfoLog(p, 2048, nil, &log)
            FileHandle.standardError.write("[station] programme : \(String(cString: log))\n".data(using: .utf8)!)
        }
        return p
    }

    private func setup(_ ctx: CGLContextObj, _ pf: CGLPixelFormatObj) {
        // Objets d'un éventuel contexte précédent : invalides ici (déjà nuls au premier appel).
        cache = nil; current = nil
        fbo = 0; fboTex = 0; fboSize = .zero
        CVOpenGLTextureCacheCreate(nil, nil, ctx, pf, nil, &cache)
        glGenVertexArrays(1, &vao)
        upProgram = compile(Upscaler.vertex, Upscaler.upscale)
        sharpProgram = compile(Upscaler.vertex, Upscaler.sharpen)
        upSrc = glGetUniformLocation(upProgram, "src")
        upIn = glGetUniformLocation(upProgram, "inSize")
        upOut = glGetUniformLocation(upProgram, "outSize")
        sharpSrc = glGetUniformLocation(sharpProgram, "src")
        sharpOrigin = glGetUniformLocation(sharpProgram, "origin")
        sharpCon = glGetUniformLocation(sharpProgram, "con")
        glContext = ctx
        ready = true
    }
}
