# apng.py dossier_images sortie.png : assemble les captures de record_slowmo.py en PNG animé.
# Chaque image n'enregistre que la zone qui a changé depuis la précédente (rectangle englobant).
import sys, os, json, zlib, struct

src, out = sys.argv[1], sys.argv[2]
meta = json.load(open(os.path.join(src, 'frames.json')))
frames = meta['frames']

def read_rgb(path):
    d = open(path, 'rb').read(); pos = 8; idat = []; w = h = 0
    while pos < len(d):
        n = struct.unpack('>I', d[pos:pos + 4])[0]; t = d[pos + 4:pos + 8]; c = d[pos + 8:pos + 8 + n]
        if t == b'IHDR': w, h = struct.unpack('>II', c[:8])
        if t == b'IDAT': idat.append(c)
        pos += 12 + n
    raw = zlib.decompress(b''.join(idat)); stride = 1 + w * 4
    rgba = b''.join(raw[y * stride + 1:(y + 1) * stride] for y in range(h))  # filtre 0 partout (nos PNG)
    rgb = bytearray(w * h * 3)
    rgb[0::3] = rgba[0::4]; rgb[1::3] = rgba[1::4]; rgb[2::3] = rgba[2::4]
    return w, h, bytes(rgb)

def chunk(t, c): return struct.pack('>I', len(c)) + t + c + struct.pack('>I', zlib.crc32(t + c) & 0xffffffff)

def bbox(a, b, w, h):
    rs = w * 3
    rows = [y for y in range(h) if a[y * rs:(y + 1) * rs] != b[y * rs:(y + 1) * rs]]
    if not rows: return None
    y0, y1 = rows[0], rows[-1] + 1
    x0, x1 = w, 0
    for y in range(y0, y1):
        ra, rb = a[y * rs:(y + 1) * rs], b[y * rs:(y + 1) * rs]
        if ra == rb: continue
        l = 0
        while ra[l * 3:l * 3 + 3] == rb[l * 3:l * 3 + 3]: l += 1
        r = w - 1
        while ra[r * 3:r * 3 + 3] == rb[r * 3:r * 3 + 3]: r -= 1
        x0 = min(x0, l); x1 = max(x1, r + 1)
    return x0, y0, x1, y1

def encode(rgb, w, x0, y0, x1, y1):
    rs = w * 3
    raw = b''.join(b'\x00' + rgb[y * rs + x0 * 3:y * rs + x1 * 3] for y in range(y0, y1))
    return zlib.compress(raw, 9)

# Images distinctes + durée de chaque image (ms)
imgs, delays, prev = [], [], None
for i, f in enumerate(frames):
    w, h, rgb = read_rgb(os.path.join(src, f['f']))
    nxt = frames[i + 1]['t'] if i + 1 < len(frames) else f['t'] + 1.0
    ms = max(10, int(round((nxt - f['t']) * 1000)))
    if prev is not None and rgb == prev:
        delays[-1] += ms; continue
    imgs.append(rgb); delays.append(ms); prev = rgb

out_b = [b'\x89PNG\r\n\x1a\n', chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)),
         chunk(b'acTL', struct.pack('>II', len(imgs), 0))]
seq = 0
for i, rgb in enumerate(imgs):
    box = (0, 0, w, h) if i == 0 else (bbox(imgs[i - 1], rgb, w, h) or (0, 0, 1, 1))
    x0, y0, x1, y1 = box
    d = min(delays[i], 65535)
    out_b.append(chunk(b'fcTL', struct.pack('>IIIIIHHBB', seq, x1 - x0, y1 - y0, x0, y0, d, 1000, 0, 0))); seq += 1
    data = encode(rgb, w, x0, y0, x1, y1)
    if i == 0: out_b.append(chunk(b'IDAT', data))
    else: out_b.append(chunk(b'fdAT', struct.pack('>I', seq) + data)); seq += 1
out_b.append(chunk(b'IEND', b''))
open(out, 'wb').write(b''.join(out_b))
print(len(frames), 'captures ->', len(imgs), 'images,', round(sum(delays) / 1000, 1), 's,', os.path.getsize(out) // 1024, 'Ko')
