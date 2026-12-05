# vidserver.py dossier_sortie : sert le dossier MirAi et enregistre les images/vidéos envoyées (PUT /frames/x.png|webm)
import http.server, os, sys, functools
OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
class H(http.server.SimpleHTTPRequestHandler):
    def do_PUT(self):
        name = os.path.basename(self.path)
        if not name.endswith(('.png', '.webm', '.mp4')): self.send_error(400); return
        open(os.path.join(OUT, name), 'wb').write(self.rfile.read(int(self.headers['Content-Length'])))
        self.send_response(201); self.end_headers()
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(('127.0.0.1', 8767), functools.partial(H, directory=ROOT)).serve_forever()
