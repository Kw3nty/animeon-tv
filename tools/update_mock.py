"""Mock of the GitHub Releases API for testing the in-app updater on an emulator.

Usage:  python tools/update_mock.py --dir <folder with AnimeOnTV-<ver>.apk> [--port 8765] [--version 1.3.0]
Build the app with:  gradlew assembleDebug -PupdateApi=http://10.0.2.2:8765
(debug builds allow plain HTTP to 10.0.2.2 = the host machine as seen from the emulator; release is HTTPS-only)

Endpoints:
  GET /repos/<owner>/<repo>/releases/latest   answer depends on the mode
  GET /dl/<file>                              files from --dir
  GET /mode?set=<mode>                        switch mode: private | uptodate | available | badsha | noapk | ratelimit | flaky
  GET /hits                                   request counters (JSON)
"""
import argparse, hashlib, json, os, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

STATE = {'mode': 'available', 'hits': {}}
LOCK = threading.Lock()
ARGS = None


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for b in iter(lambda: f.read(1 << 20), b''):
            h.update(b)
    return h.hexdigest()


class H(BaseHTTPRequestHandler):
    def log_message(self, fmt, *a):
        print('%s %s' % (self.address_string(), fmt % a), flush=True)

    def base(self):
        https = self.headers.get('X-Forwarded-Proto') == 'https' or 'Cf-Ray' in self.headers
        return ('https' if https else 'http') + '://' + self.headers.get('Host', 'localhost')

    def send(self, code, body, ctype='application/json'):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=False, indent=1)
        if isinstance(body, str):
            body = body.encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        u = urlparse(self.path)
        p = u.path
        with LOCK:
            STATE['hits'][p] = STATE['hits'].get(p, 0) + 1
            mode = STATE['mode']
        if p == '/mode':
            m = parse_qs(u.query).get('set', [''])[0]
            if m:
                with LOCK:
                    STATE['mode'] = m
            return self.send(200, {'mode': STATE['mode']})
        if p == '/hits':
            return self.send(200, STATE)
        if p.endswith('/releases/latest'):
            if mode == 'private':
                return self.send(404, {'message': 'Not Found', 'status': '404'})
            if mode == 'ratelimit':
                return self.send(403, {'message': 'API rate limit exceeded'})
            ver = ARGS.current if mode == 'uptodate' else ARGS.version
            apk = f'AnimeOnTV-{ver}.apk'
            path = os.path.join(ARGS.dir, apk)
            assets = []
            if mode != 'noapk' and os.path.exists(path):
                assets.append({'name': apk, 'size': os.path.getsize(path),
                               'browser_download_url': f'{self.base()}/dl/{apk}'})
                assets.append({'name': apk + '.sha256', 'size': 80,
                               'browser_download_url': f'{self.base()}/dl/{apk}.sha256'})
            return self.send(200, {
                'tag_name': f'v{ver}', 'name': f'AnimeON TV {ver}', 'draft': False, 'prerelease': False,
                'html_url': f'https://github.com/Kw3nty/animeon-tv/releases/tag/v{ver}',
                'body': f'## AnimeON TV {ver}\r\n\r\n### Добавлено\r\n- **Автообновление** через GitHub Releases.\r\n'
                        f'- Кнопка «Проверить обновления» в профиле.\r\n\r\n'
                        f'Полный список изменений — в [CHANGELOG.md](https://example.com).\r\n\r\n---\r\n\r\n**English:** test.',
                'assets': assets,
            })
        if p.startswith('/dl/'):
            name = os.path.basename(p[4:])
            if name.endswith('.sha256'):
                apk = os.path.join(ARGS.dir, name[:-7])
                if not os.path.exists(apk):
                    return self.send(404, 'no file', 'text/plain')
                h = '0' * 64 if mode == 'badsha' else sha256(apk)
                return self.send(200, f'{h}  {name[:-7]}\n', 'text/plain')
            f = os.path.join(ARGS.dir, name)
            if not os.path.exists(f):
                return self.send(404, 'no file', 'text/plain')
            size = os.path.getsize(f)
            # "flaky": the first download of each APK breaks off halfway (the app must retry by itself)
            with LOCK:
                cut = mode == 'flaky' and STATE['hits'][p] % 2 == 1
            self.send_response(200)
            self.send_header('Content-Type', 'application/vnd.android.package-archive')
            self.send_header('Content-Length', str(size))
            self.end_headers()
            sent = 0
            with open(f, 'rb') as fh:
                for b in iter(lambda: fh.read(64 * 1024), b''):
                    if cut and sent >= size // 2:
                        self.close_connection = True
                        return
                    self.wfile.write(b)
                    sent += len(b)
            return
        self.send(404, {'message': 'Not Found'})


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('--dir', required=True)
    ap.add_argument('--port', type=int, default=8765)
    ap.add_argument('--version', default='1.3.0', help='version offered in "available" mode')
    ap.add_argument('--current', default='1.2.9', help='version returned in "uptodate" mode')
    ap.add_argument('--mode', default='available')
    ARGS = ap.parse_args()
    STATE['mode'] = ARGS.mode
    print(f'update mock on :{ARGS.port}, dir={ARGS.dir}, mode={ARGS.mode}', flush=True)
    ThreadingHTTPServer(('0.0.0.0', ARGS.port), H).serve_forever()
