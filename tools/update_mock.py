"""Mock of GitHub (the Releases API and the site) for testing the in-app updater on an emulator.

Usage:  python tools/update_mock.py --dir <folder with AnimeOnTV-<ver>.apk> [--port 8765] [--version 1.3.0] [--notes notes.md]
Build the app with:  gradlew assembleDebug -PupdateApi=http://10.0.2.2:8765 -PupdateWeb=http://10.0.2.2:8765/web
(debug builds allow plain HTTP to 10.0.2.2 = the host machine as seen from the emulator; release is HTTPS-only)

Endpoints:
  GET /repos/<owner>/<repo>/releases/latest          the API; the answer depends on the mode
  GET /web/<owner>/<repo>/releases/latest            the site: redirects to .../releases/tag/v<version>
  GET /web/<owner>/<repo>/releases/download/<tag>/<file>   the site: redirects to /dl/<file>
  GET /web/<owner>/<repo>/releases.atom              the site: the releases feed with the notes as HTML
  GET /dl/<file>                                     files from --dir
  GET /mode?set=<mode>[&version=<ver>]               switch mode (and the version on offer)
  GET /hits[?reset=1]                                request counters (JSON)

Modes:
  available    a newer release (--version)          uptodate     the latest release is --current
  private      404 everywhere                       noapk        a release without files
  badsha       wrong checksum                       flaky        the first download of each APK breaks off halfway
  ratelimit    the API answers 403, the site works  apidown      the API answers 500, the site works
  blocked      the API answers 403 and the site 429 norelease    the API answers 403, the site has no releases
  sitenoapk    the API answers 403, the release on the site has no files
"""
import argparse, hashlib, html, json, os, re, threading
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


def notes(ver):
    """The release description (markdown), as the release workflow writes it."""
    if ARGS.notes:
        return open(ARGS.notes, encoding='utf-8').read().replace('{version}', ver)
    return (f'## AnimeON TV {ver}\r\n\r\n### Добавлено\r\n- **Автообновление** через GitHub Releases.\r\n'
            f'- Кнопка «Проверить обновления» в профиле.\r\n\r\n'
            f'Полный список изменений — в [CHANGELOG.md](https://example.com).\r\n\r\n---\r\n\r\n**English:** test.')


def md_to_html(md):
    """The little of markdown the notes use, the way GitHub renders it into the releases feed."""
    def inline(s):
        s = html.escape(s, quote=True)
        s = re.sub(r'\*\*(.+?)\*\*', r'<strong>\1</strong>', s)
        s = re.sub(r'`(.+?)`', r'<code>\1</code>', s)
        return re.sub(r'\[([^\]]+)\]\(([^)]*)\)', r'<a href="\2">\1</a>', s)
    out, in_list = [], False
    for line in md.replace('\r', '').split('\n'):
        t = line.strip()
        item = re.match(r'[-*]\s+(.*)', t)
        if in_list and not item:
            out.append('</ul>')
            in_list = False
        if not t:
            continue
        head = re.match(r'(#{1,6})\s*(.*)', t)
        if head:
            out.append('<h%d>%s</h%d>' % (len(head.group(1)), inline(head.group(2)), len(head.group(1))))
        elif t == '---':
            out.append('<hr>')
        elif item:
            if not in_list:
                out.append('<ul>')
                in_list = True
            out.append('<li>%s</li>' % inline(item.group(1)))
        else:
            out.append('<p>%s</p>' % inline(t))
    if in_list:
        out.append('</ul>')
    return '\n'.join(out)


class H(BaseHTTPRequestHandler):
    # keep-alive: the emulator's network loses the tail of a big file when the server closes the connection right after it
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *a):
        print('%s %s' % (self.address_string(), fmt % a), flush=True)

    def base(self):
        https = self.headers.get('X-Forwarded-Proto') == 'https' or 'Cf-Ray' in self.headers
        return ('https' if https else 'http') + '://' + self.headers.get('Host', 'localhost')

    def send(self, code, body, ctype='application/json', headers=None):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=False, indent=1)
        if isinstance(body, str):
            body = body.encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(body)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def version(self, mode):
        return ARGS.current if mode == 'uptodate' else ARGS.version

    def web(self, mode, repo, rest):
        """The site: github.com/<owner>/<repo>/..."""
        root = f'/web/{repo}'
        if mode == 'private':
            return self.send(404, 'Not Found', 'text/html')
        if mode == 'blocked':
            return self.send(429, 'Too Many Requests', 'text/html')
        ver = self.version(mode)
        if rest == 'releases/latest':
            to = f'{root}/releases' if mode == 'norelease' else f'{root}/releases/tag/v{ver}'
            return self.send(302, '', 'text/html', {'Location': self.base() + to})
        if rest == 'releases' or rest.startswith('releases/tag/'):
            return self.send(200, '<html><body>release page</body></html>', 'text/html')
        if rest == 'releases.atom':
            entries = '' if mode == 'norelease' else ''.join(
                f'<entry>\n<id>tag:github.com,2008:Repository/1/v{v}</id>\n<updated>2026-01-01T00:00:00Z</updated>\n'
                f'<link rel="alternate" type="text/html" href="{self.base()}{root}/releases/tag/v{v}"/>\n'
                f'<title>AnimeON TV {v}</title>\n<content type="html">{html.escape(md_to_html(notes(v)), quote=True)}</content>\n</entry>\n'
                for v in dict.fromkeys((ver, ARGS.current)))
            feed = f'<?xml version="1.0" encoding="UTF-8"?>\n<feed xmlns="http://www.w3.org/2005/Atom">\n<title>Release notes</title>\n{entries}</feed>\n'
            return self.send(200, feed, 'application/atom+xml; charset=utf-8')
        m = re.fullmatch(r'releases/download/([^/]+)/([^/]+)', rest)
        if m:
            if mode in ('noapk', 'sitenoapk'):
                return self.send(404, 'Not Found', 'text/html')
            return self.send(302, '', 'text/html', {'Location': f'{self.base()}/dl/{m.group(2)}'})
        return self.send(404, 'Not Found', 'text/html')

    def do_GET(self):
        u = urlparse(self.path)
        p = u.path
        if p == '/mode':
            q = parse_qs(u.query)
            with LOCK:
                if q.get('set', [''])[0]:
                    STATE['mode'] = q['set'][0]
                if q.get('version', [''])[0]:
                    ARGS.version = q['version'][0]
            return self.send(200, {'mode': STATE['mode'], 'version': ARGS.version})
        if p == '/hits':
            with LOCK:
                snap = {'mode': STATE['mode'], 'hits': dict(STATE['hits'])}
                if parse_qs(u.query).get('reset', [''])[0]:
                    STATE['hits'] = {}
            return self.send(200, snap)
        with LOCK:
            STATE['hits'][p] = STATE['hits'].get(p, 0) + 1
            mode = STATE['mode']
        w = re.fullmatch(r'/web/([^/]+/[^/]+)/(.+)', p)
        if w:
            return self.web(mode, w.group(1), w.group(2))
        if p.endswith('/releases/latest'):
            if mode == 'private':
                return self.send(404, {'message': 'Not Found', 'status': '404'})
            if mode in ('ratelimit', 'blocked', 'norelease', 'sitenoapk'):
                return self.send(403, {'message': 'API rate limit exceeded'})
            if mode == 'apidown':
                return self.send(500, {'message': 'Server Error'})
            ver = self.version(mode)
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
                'body': notes(ver),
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
            # "bytes=0-0": the app asks for the first byte to learn that the file exists and how big it is
            rng = re.fullmatch(r'bytes=(\d+)-(\d*)', self.headers.get('Range', ''))
            if rng:
                a = int(rng.group(1))
                b = min(int(rng.group(2)) if rng.group(2) else size - 1, size - 1)
                with open(f, 'rb') as fh:
                    fh.seek(a)
                    part = fh.read(b - a + 1)
                return self.send(206, part, 'application/vnd.android.package-archive', {'Content-Range': f'bytes {a}-{b}/{size}'})
            # "flaky": the first download of each APK breaks off halfway (the app must retry by itself)
            with LOCK:
                STATE['hits'][p + ' (full)'] = STATE['hits'].get(p + ' (full)', 0) + 1
                cut = mode == 'flaky' and STATE['hits'][p + ' (full)'] % 2 == 1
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
    ap.add_argument('--notes', help='markdown file with the release description ("{version}" is replaced)')
    ARGS = ap.parse_args()
    STATE['mode'] = ARGS.mode
    print(f'update mock on :{ARGS.port}, dir={ARGS.dir}, mode={ARGS.mode}', flush=True)
    ThreadingHTTPServer(('0.0.0.0', ARGS.port), H).serve_forever()
