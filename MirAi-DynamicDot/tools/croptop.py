# croptop.py entree.png sortie.png lignes : garde les N premières lignes d'un PNG
import sys, zlib, struct
src, dst, rows = sys.argv[1], sys.argv[2], int(sys.argv[3])
d = open(src, 'rb').read()
pos, chunks = 8, []
while pos < len(d):
    n = struct.unpack('>I', d[pos:pos+4])[0]; t = d[pos+4:pos+8]
    chunks.append((t, d[pos+8:pos+8+n])); pos += 12 + n
ihdr = chunks[0][1]
w, h, depth, ctype = struct.unpack('>IIBB', ihdr[:10])
bpp = {6: 4, 2: 3, 0: 1, 4: 2}[ctype] * depth // 8
raw = zlib.decompress(b''.join(c for t, c in chunks if t == b'IDAT'))
raw = raw[:(1 + w * bpp) * min(rows, h)]
def chunk(t, c): return struct.pack('>I', len(c)) + t + c + struct.pack('>I', zlib.crc32(t + c) & 0xffffffff)
open(dst, 'wb').write(d[:8] + chunk(b'IHDR', struct.pack('>II', w, min(rows, h)) + ihdr[8:]) + chunk(b'IDAT', zlib.compress(raw)) + chunk(b'IEND', b''))
