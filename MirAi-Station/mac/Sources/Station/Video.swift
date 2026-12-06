import AVFoundation
import CoreMedia

/// Transforme le flux H.264 (Annex B, venant de MediaCodec) en images pour
/// AVSampleBufferDisplayLayer, qui décode avec VideoToolbox.
final class Video {
    private(set) var format: CMVideoFormatDescription?

    /// Coupe un buffer Annex B en NAL (sans les codes de début 00 00 01 / 00 00 00 01).
    static func nals(_ d: Data) -> [Data] {
        var out: [Data] = []
        let b = [UInt8](d)
        var i = 0, start = -1
        while i + 2 < b.count {
            if b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 {
                if start >= 0 {
                    var end = i
                    if end > start && b[end - 1] == 0 { end -= 1 }
                    out.append(Data(b[start..<end]))
                }
                i += 3
                start = i
            } else {
                i += 1
            }
        }
        if start >= 0 && start < b.count { out.append(Data(b[start...])) }
        return out
    }

    /// SPS/PPS : décrit le format vidéo. Rend true si le format a changé.
    func config(_ d: Data) -> Bool {
        let units = Video.nals(d)
        guard let sps = units.first(where: { ($0.first ?? 0) & 0x1f == 7 }),
              let pps = units.first(where: { ($0.first ?? 0) & 0x1f == 8 }) else { return false }
        var desc: CMVideoFormatDescription?
        let status = sps.withUnsafeBytes { s in
            pps.withUnsafeBytes { p in
                let ptrs = [s.bindMemory(to: UInt8.self).baseAddress!, p.bindMemory(to: UInt8.self).baseAddress!]
                let sizes = [sps.count, pps.count]
                return CMVideoFormatDescriptionCreateFromH264ParameterSets(
                    allocator: nil, parameterSetCount: 2, parameterSetPointers: ptrs,
                    parameterSetSizes: sizes, nalUnitHeaderLength: 4, formatDescriptionOut: &desc)
            }
        }
        guard status == noErr, let desc else { return false }
        let changed = format == nil || !CMFormatDescriptionEqual(format!, otherFormatDescription: desc)
        format = desc
        return changed
    }

    /// Image encodée → CMSampleBuffer prêt à afficher tout de suite.
    func sample(_ d: Data) -> CMSampleBuffer? {
        guard let format else { return nil }
        var avcc = Data()
        for n in Video.nals(d) {
            let t = (n.first ?? 0) & 0x1f
            if t == 7 || t == 8 { continue }
            withUnsafeBytes(of: UInt32(n.count).bigEndian) { avcc.append(contentsOf: $0) }
            avcc.append(n)
        }
        if avcc.isEmpty { return nil }

        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(
            allocator: nil, memoryBlock: nil, blockLength: avcc.count, blockAllocator: nil,
            customBlockSource: nil, offsetToData: 0, dataLength: avcc.count, flags: 0,
            blockBufferOut: &block) == noErr, let block else { return nil }
        _ = avcc.withUnsafeBytes {
            CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block,
                                          offsetIntoDestination: 0, dataLength: avcc.count)
        }
        var sample: CMSampleBuffer?
        var size = avcc.count
        guard CMSampleBufferCreateReady(
            allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1,
            sampleTimingEntryCount: 0, sampleTimingArray: nil, sampleSizeEntryCount: 1,
            sampleSizeArray: &size, sampleBufferOut: &sample) == noErr, let sample else { return nil }
        if let atts = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true),
           CFArrayGetCount(atts) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(atts, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dict,
                Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return sample
    }
}
