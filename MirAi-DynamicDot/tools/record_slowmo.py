# record_slowmo.py dossier [ralenti]
# Démo des animations du Dot filmée image par image : les animations d'Android sont
# ralenties (échelle d'animation), on prend des captures d'écran en continu, et
# l'horodatage est divisé par le ralenti au montage (tools/assemble.html).
# Nécessaire quand l'émulateur ne sait pas enregistrer de vidéo (rendu logiciel).
import sys, os, time, json, threading, queue, subprocess, struct, zlib
from array import array

OUT = sys.argv[1]; SLOW = float(sys.argv[2]) if len(sys.argv) > 2 else 12.0
# lignes gardées en haut de l'écran (0 = tout l'écran) et scénario (« full » ou « unlock »)
ROWS = int(sys.argv[3]) if len(sys.argv) > 3 else 0
SCENE = sys.argv[4] if len(sys.argv) > 4 else 'full'
os.makedirs(OUT, exist_ok=True)
ADB = os.path.expanduser('~/Library/Android/sdk/platform-tools/adb')
def adb(*a): return subprocess.run([ADB, *a], capture_output=True)
def sh(cmd): return adb('shell', cmd)
def rx(action): sh(f'am broadcast -a {action} -n com.mirai.dynamicdot/.app.TestActionReceiver')
def ctl(what, extra=''): sh(f'am broadcast -a com.mirai.dynamicdot.action.CONTROL --es what {what} {extra}')
def wait(s): time.sleep(s * SLOW)

def png(path, w, h, rgba):
    raw = b''.join(b'\x00' + rgba[y * w * 4:(y + 1) * w * 4] for y in range(h))
    def chunk(t, c): return struct.pack('>I', len(c)) + t + c + struct.pack('>I', zlib.crc32(t + c) & 0xffffffff)
    with open(path, 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0))
                + chunk(b'IDAT', zlib.compress(raw, 3)) + chunk(b'IEND', b''))

frames, q, stop = [], queue.Queue(), threading.Event()
t_start = None

def grab():
    while not stop.is_set():
        t = time.time()
        data = adb('exec-out', f'screencap | head -c {16 + 1080 * 4 * ROWS}' if ROWS else 'screencap').stdout
        if len(data) > 16: q.put((t, data))

def encode():
    while not (stop.is_set() and q.empty()):
        try: t, data = q.get(timeout=0.5)
        except queue.Empty: continue
        w, h = struct.unpack('<II', data[:8])
        if ROWS: h = min(h, (len(data) - 16) // (w * 4))
        px = data[16:16 + w * h * 4]
        half = array('I')
        for y in range(0, h, 2):                    # moitié de la résolution
            half.extend(array('I', px[y * w * 4:(y + 1) * w * 4])[::2])
        name = f'f{len(frames):05d}.png'
        png(os.path.join(OUT, name), w // 2, (h + 1) // 2, half.tobytes())
        frames.append({'t': round((t - t_start) / SLOW, 4), 'f': name})

# État de départ propre
sh('svc power stayon true'); sh('input keyevent KEYCODE_WAKEUP'); sh('wm dismiss-keyguard')
rx('com.mirai.dynamicdot.TEST_STOP'); sh('input keyevent KEYCODE_HOME'); time.sleep(3)
sh(f'settings put global animator_duration_scale {SLOW}'); time.sleep(2)

t_start = time.time()
# une seule capture à la fois : deux captures simultanées renvoient des images figées
workers = [threading.Thread(target=grab), threading.Thread(target=encode)]
for w in workers: w.start()
try:
    wait(1.0)
    if SCENE in ('full', 'dot', 'unlock'):
        print('déverrouillage'); ctl('unlock'); wait(4.4)
        if SCENE == 'unlock': raise SystemExit
        print('musique'); rx('com.mirai.dynamicdot.TEST_MUSIC'); wait(1.8)
        print('déplier'); sh('input tap 540 64'); wait(2.6)
        print('replier'); sh('input swipe 540 300 540 30 120'); wait(1.6)
        print('minuteur → bulle'); rx('com.mirai.dynamicdot.TEST_TIMER'); wait(2.4)
        print('toucher la bulle'); sh('input tap 872 64'); wait(2.6)
        print('replier'); sh('input swipe 540 300 540 30 120'); wait(1.6)
    if SCENE in ('full', 'glass'):
        rx('com.mirai.dynamicdot.TEST_MESSAGE'); wait(2.5)
        print('volet'); sh('cmd statusbar expand-notifications'); wait(2.5)
        print('réglages rapides'); sh('cmd statusbar expand-settings'); wait(2.5)
        print('menu marche/arrêt'); sh('input tap 984 2256'); wait(3.0)
        sh('input keyevent KEYCODE_BACK'); wait(0.8); sh('cmd statusbar collapse'); wait(1.5)
        print('volume'); sh('input keyevent KEYCODE_VOLUME_UP'); wait(0.3); sh('input keyevent KEYCODE_VOLUME_DOWN'); wait(2.5)
        print('Sōma'); ctl('soma', '--ez on true --ei seconds 3'); wait(4.0)
    print('fin'); rx('com.mirai.dynamicdot.TEST_STOP'); wait(1.0)
finally:
    stop.set()
    for w in workers: w.join()
    sh('settings put global animator_duration_scale 1'); sh('svc power stayon false')
    frames.sort(key=lambda x: x['t'])
    json.dump({'slow': SLOW, 'frames': frames}, open(os.path.join(OUT, 'frames.json'), 'w'))
    print(len(frames), 'images,', round(frames[-1]['t'], 1) if frames else 0, 's')
