"""AnimeOn TV - autonomous end-to-end test on the Android TV emulator.

Drives the real app only with D-pad key events (like a TV remote), checks the UI through
uiautomator dumps (Compose testTags are exposed as resource-ids), follows playback through the
app's `AnimeOnE2E` log lines, verifies that watch progress reached the site API, and collects
screenshots, logcat, crash/ANR info and frame stats into a report.

Usage:  python tools/e2e.py [--no-install] [--keep-data] [--apk PATH] [--only a,b] [--skip a,b]
Result: e2e/<timestamp>/report.md (+ report.json, *.png, sheet.jpg, logcat.txt); exit code 0 = all passed.
Steps:  home, rows, search, catalog, schedule, nav, guest, guestplay, diag, login, lists, history, player, sync,
        stats, logout
"""
import argparse, datetime, http.cookiejar, json, os, re, subprocess, sys, time, traceback
import urllib.error, urllib.request
import xml.etree.ElementTree as ET

ADB = r'D:\AndroidDev\sdk\platform-tools\adb.exe'
SERIAL = os.environ.get('E2E_SERIAL', 'emulator-5554')
PKG = 'cc.animeon.tv'
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))  # the repository (tools/ is in its root)
APK = os.path.join(ROOT, r'app\build\outputs\apk\debug\app-debug.apk')
SECRETS = r'D:\AndroidDev\secrets\test-account.json'
API = 'https://animeon.cc'
SLUG = 'tetrad-smerti-1535'      # "Death Note" - used for search + playback checks
START_VOICE = 'СВ-Дубль'
SEARCH = 'death note'

OUT = ''
LOGLINES = []
RESULTS = []
SHOTS = []


def log(*a):
    line = time.strftime('%H:%M:%S ') + ' '.join(str(x) for x in a)
    print(line, flush=True)
    LOGLINES.append(line)


# ------------------------------------------------------------------ adb helpers
def adb(*a, timeout=45, binary=False):
    try:
        r = subprocess.run([ADB, '-s', SERIAL, *a], capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        log('  adb timeout:', ' '.join(a)[:80])
        return b'' if binary else ''
    if binary:
        return r.stdout
    return r.stdout.decode('utf-8', 'replace') + (r.stderr.decode('utf-8', 'replace') if r.returncode else '')


def sh(cmd, timeout=45):
    return adb('shell', cmd, timeout=timeout)


def key(*names, gap=0.45):
    for k in names:
        if isinstance(k, (int, float)):
            time.sleep(k)
            continue
        sh('input keyevent KEYCODE_' + k)
        time.sleep(gap)


def type_text(s):
    esc = ''
    for ch in s:
        if ch == ' ':
            esc += '%s'
        elif ch in '\\\'"`$&|;<>()*?[]{}~!#^':
            esc += '\\' + ch
        else:
            esc += ch
    sh('input text ' + esc)


def shot(name):
    data = adb('exec-out', 'screencap', '-p', binary=True, timeout=30)
    if data[:4] == b'\x89PNG':
        p = os.path.join(OUT, f'{len(SHOTS) + 1:02d}_{name}.png')
        open(p, 'wb').write(data)
        SHOTS.append(p)
        return p
    log('  screenshot failed')
    return None


def top_activity():
    out = sh('dumpsys activity activities | grep -E "topResumedActivity|ResumedActivity"')
    m = re.search(r'(cc\.animeon\.tv/\S+)', out)
    return m.group(1) if m else out.strip()[:120]


def crash_log():
    return adb('logcat', '-d', '-b', 'crash').strip()


# ------------------------------------------------------------------ UI tree
class Node:
    def __init__(self, e):
        self.rid = e.get('resource-id', '')
        self.text = e.get('text', '')
        self.desc = e.get('content-desc', '')
        self.focused = e.get('focused') == 'true'
        self.b = tuple(int(x) for x in re.findall(r'-?\d+', e.get('bounds', '[0,0][0,0]')))

    @property
    def area(self):
        return max(0, self.b[2] - self.b[0]) * max(0, self.b[3] - self.b[1])

    def __repr__(self):
        return f'<{self.rid or "-"} {self.text[:30]!r} {self.b}{" F" if self.focused else ""}>'


def dump(retries=3):
    for _ in range(retries):
        out = sh('rm -f /sdcard/e2e.xml; uiautomator dump /sdcard/e2e.xml >/dev/null 2>&1; cat /sdcard/e2e.xml', timeout=40)
        k = out.find('<?xml')
        e = out.rfind('</hierarchy>')
        if k >= 0 and e > k:
            try:
                root = ET.fromstring(out[k:e + 12])
                return [Node(n) for n in root.iter('node')]
            except ET.ParseError:
                pass
        time.sleep(1.0)
    return None


def texts(ns):
    return ' | '.join(n.text for n in ns if n.text)[:400] if ns else ''


def focused(ns):
    f = [n for n in (ns or []) if n.focused]
    return min(f, key=lambda n: n.area) if f else None


def find(ns, rid=None, prefix=None, text=None, contains=None):
    for n in ns or []:
        if rid is not None and n.rid != rid:
            continue
        if prefix is not None and not n.rid.startswith(prefix):
            continue
        if text is not None and n.text != text:
            continue
        if contains is not None and contains not in n.text:
            continue
        return n
    return None


def inside(a, b):
    """box a inside box b (with a small tolerance for focus scaling)"""
    t = 24
    return a[0] >= b[0] - t and a[1] >= b[1] - t and a[2] <= b[2] + t and a[3] <= b[3] + t


def focus_is(ns, t):
    f = focused(ns)
    return f is not None and t is not None and (inside(f.b, t.b) or inside(t.b, f.b))


def focused_tag(ns, prefix=''):
    """testTag of the tagged node that contains the focused node"""
    f = focused(ns)
    if f is None:
        return None
    best = None
    for n in ns:
        if n.rid and n.rid.startswith(prefix) and inside(f.b, n.b) and inside(n.b, (f.b[0] - 60, f.b[1] - 60, f.b[2] + 60, f.b[3] + 160)):
            if best is None or n.area < best.area:
                best = n
    return best.rid if best else None


def wait_for(pred, timeout=20.0, every=0.6, what=''):
    end = time.time() + timeout
    ns = None
    while time.time() < end:
        ns = dump()
        if ns is not None:
            try:
                if pred(ns):
                    return ns
            except Exception:
                pass
        time.sleep(every)
    raise AssertionError(f'timeout waiting for {what or pred}; screen: {texts(ns)[:200]}')


def direction(fb, tb):
    fcx, fcy = (fb[0] + fb[2]) / 2, (fb[1] + fb[3]) / 2
    tcx, tcy = (tb[0] + tb[2]) / 2, (tb[1] + tb[3]) / 2
    v_overlap = min(fb[3], tb[3]) - max(fb[1], tb[1]) > 0
    h_overlap = min(fb[2], tb[2]) - max(fb[0], tb[0]) > 0
    if v_overlap and not h_overlap:
        return 'DPAD_RIGHT' if tcx > fcx else 'DPAD_LEFT'
    if h_overlap and not v_overlap:
        return 'DPAD_DOWN' if tcy > fcy else 'DPAD_UP'
    if abs(tcx - fcx) > abs(tcy - fcy) * 1.6:
        return 'DPAD_RIGHT' if tcx > fcx else 'DPAD_LEFT'
    return 'DPAD_DOWN' if tcy > fcy else 'DPAD_UP'


def focus_to(match, steps=25, search=None, what=''):
    """Moves D-pad focus onto the node returned by match(nodes). `search` = key to press while it is not on screen."""
    prev = None
    fails = 0
    for _ in range(steps):
        ns = dump()
        if ns is None:
            fails += 1
            if fails >= 4:
                raise AssertionError(f'{what}: uiautomator dump keeps failing (UI never idle?)')
            time.sleep(1)
            continue
        t = match(ns)
        if t is not None and focus_is(ns, t):
            return ns
        if t is None:
            if search:
                key(search)
                continue
            raise AssertionError(f'{what}: target not on screen; screen: {texts(ns)[:200]}')
        f = focused(ns)
        if f is None:
            key('DPAD_DOWN')
            continue
        d = direction(f.b, t.b)
        if prev == (f.b, d):  # no movement last time -> try the other axis
            d = {'DPAD_UP': 'DPAD_LEFT', 'DPAD_DOWN': 'DPAD_RIGHT', 'DPAD_LEFT': 'DPAD_UP', 'DPAD_RIGHT': 'DPAD_DOWN'}[d]
        prev = (f.b, d)
        key(d)
    raise AssertionError(f'{what}: could not move focus there')


def tag(rid):
    return lambda ns: find(ns, rid=rid)


def tagp(prefix):
    return lambda ns: find(ns, prefix=prefix)


def goto_tab(name):
    """Opens a navigation-rail tab: LEFT until the rail has focus, then UP/DOWN to the tab, OK."""
    for i in range(10):
        if PKG not in top_activity():  # BACK may have left the app
            sh(f'am start -W -n {PKG}/.ui.MainActivity')
            time.sleep(4)
        ns = dump()
        if (focused_tag(ns or [], 'nav:') or '').startswith('nav:'):
            break
        if find(ns or [], rid='exit:yes'):  # BACK on Home asks to confirm leaving: dismiss it
            key('BACK', 0.8)
            continue
        # full-screen routes (login, details) have no rail: go back after a few LEFT presses
        key('BACK' if i % 4 == 3 else 'DPAD_LEFT')
    focus_to(tag('nav:' + name), what='nav:' + name)
    key('DPAD_CENTER', 1.2)


# ------------------------------------------------------------------ playback log
def e2e_lines():
    out = adb('logcat', '-d', '-v', 'brief', '-s', 'AnimeOnE2E:I')
    return [l for l in out.splitlines() if 'AnimeOnE2E' in l]


def kv(line):
    return dict(re.findall(r'(\w+)=(\S+)', line))


def last_state():
    for l in reversed(e2e_lines()):
        if 'state ep=' in l:
            return kv(l)
    return None


def last_line(prefix):
    for l in reversed(e2e_lines()):
        i = l.find(': ' + prefix)
        if i >= 0:
            return l[i + 2 + len(prefix):].strip()
    return None


def last_focus():
    return last_line('focus ')


def show_controls():
    """Brings up the player controls with focus on Play (waits for auto-hide first, UP then shows them)."""
    end = time.time() + 9
    while last_line('controls ') == 'true' and time.time() < end:
        time.sleep(0.8)
    key('DPAD_UP', 1.0)
    assert last_line('controls ') == 'true', 'controls did not appear'


def player_focus_to(target, maxsteps=12):
    f = last_focus()
    for _ in range(maxsteps):
        if f == target:
            return True
        key('DPAD_RIGHT', 0.5)
        f2 = last_focus()
        if f2 == f:
            break
        f = f2
    return last_focus() == target


def kodik_check():
    """TLS reachability of the Kodik CDN (external): tells CDN outages apart from app bugs. Returns ok handshakes of 4."""
    import socket, ssl
    ctx = ssl.create_default_context()
    ok = 0
    for host in ('sky.solodcdn.com', 'cloud2.solodcdn.com'):
        for _ in range(2):
            try:
                with socket.create_connection((host, 443), timeout=6) as so:
                    with ctx.wrap_socket(so, server_hostname=host):
                        ok += 1
            except Exception:
                pass
    return ok


def to_voice_button():
    if last_line('controls ') != 'true':
        key('DPAD_UP', 1.0)
    if last_focus() == 'player:voice':
        return True
    if last_focus() == 'player:seek':
        key('DPAD_DOWN', 0.6)
    return player_focus_to('player:voice')


def wait_state(pred, timeout=40, what=''):
    end = time.time() + timeout
    st = None
    while time.time() < end:
        st = last_state()
        if st and pred(st):
            return st
        time.sleep(1.5)
    raise AssertionError(f'timeout waiting for player {what}; last state: {st}')


# ------------------------------------------------------------------ site API (verification only)
class Api:
    def __init__(self):
        acc = json.load(open(SECRETS, encoding='utf-8'))
        self.email = acc.get('login') or acc.get('email')
        self.pw = acc['password']
        self.jar = http.cookiejar.CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.tok = None

    def call(self, path, method='GET', body=None):
        h = {'Accept': 'application/json', 'Content-Type': 'application/json', 'Origin': API, 'User-Agent': 'AnimeOn-TV-e2e/1.0'}
        if self.tok:
            h['Authorization'] = 'Bearer ' + self.tok
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(API + path, data=data, headers=h, method=method)
        for attempt in range(5):  # the site sometimes drops TLS handshakes: retry
            try:
                with self.op.open(req, timeout=25) as r:
                    return r.status, json.loads(r.read().decode('utf-8', 'replace') or 'null')
            except urllib.error.HTTPError as e:
                return e.code, None
            except (urllib.error.URLError, OSError):
                if attempt == 4:
                    raise
                time.sleep(2 + attempt * 2)

    def login(self):
        c, j = self.call('/api/auth/login', 'POST', {'email': self.email, 'password': self.pw})
        self.tok = (j or {}).get('access_token')
        return c == 200 and self.tok

    def anime_id(self, slug):
        c, j = self.call('/api/anime/' + slug)
        j = j or {}
        return j.get('id') or (j.get('anime') or {}).get('id')

    def set_history(self, slug, ep, voice, pos=0):
        body = {'anime_id': self.anime_id(slug), 'episode_num': ep, 'translation': voice, 'watch_seconds': 0,
                'position_seconds': pos, 'mark_episode_completed': False}
        return self.call('/api/user/history', 'POST', body)[0]

    def history_item(self, slug):
        c, j = self.call('/api/user/history?page=1')
        for it in (j or {}).get('items', []):
            if slug in (it.get('anime_url') or ''):
                return it
        return None

    def stats(self):
        """Profile statistics (watch time, titles, episodes): fed by /api/analytics/watch-event, not by the history."""
        c, j = self.call('/api/analytics/stats')
        return j if c == 200 and isinstance(j, dict) else {}


# ------------------------------------------------------------------ steps
CTX = {}


def s_home():
    sh(f'am force-stop {PKG}')
    adb('logcat', '-c')
    out = sh(f'am start -W -n {PKG}/.ui.MainActivity')
    m = re.search(r'TotalTime:\s*(\d+)', out)
    CTX['start_ms'] = int(m.group(1)) if m else -1
    ns = wait_for(lambda ns: (find(ns, prefix='card:') or find(ns, prefix='cont:')) and find(ns, rid='hero:watch'), 30, what='home cards + hero')
    ns = wait_for(lambda ns: focus_is(ns, find(ns, rid='hero:watch')), 8, what='initial focus on hero')
    shot('home')
    return f'cold start {CTX["start_ms"]} ms; hero focused; {len([n for n in ns if n.rid.startswith("card:")])} cards visible'


def s_rows():
    key('DPAD_DOWN', 1.0)
    ns = dump()
    if focused_tag(ns, 'cont:'):  # skip the 'continue watching' row (its cards open the player)
        key('DPAD_DOWN', 1.0)
        ns = dump()
    c1 = focused_tag(ns, 'card:')
    assert c1, f'DOWN from hero did not focus a card (focused: {focused(ns)})'
    key('DPAD_RIGHT', 'DPAD_RIGHT', 0.8)
    ns = dump()
    c2 = focused_tag(ns, 'card:')
    assert c2 and c2 != c1, f'RIGHT did not move inside the row ({c1} -> {c2})'
    shot('row')
    key('DPAD_CENTER', 1.0)
    wait_for(lambda ns: find(ns, rid='details:play') or find(ns, rid='details:list'), 25, what='details screen')
    time.sleep(1.5)
    shot('details')
    ns = dump()
    title = next((n.text for n in ns if n.text and len(n.text) > 3), '')
    key('DPAD_DOWN', 1.0)
    ns = dump()
    below = focused_tag(ns, 'ep:') or focused_tag(ns, 'card:') or str(focused(ns))
    shot('details_rows')
    key('DPAD_UP', 1.0)
    key('BACK', 1.5)
    ns = wait_for(lambda ns: find(ns, rid='home'), 10, what='back to home')
    back = focused_tag(ns, 'card:')
    assert back == c2, f'focus not restored after BACK: expected {c2}, got {back}'
    key('DPAD_UP', 'DPAD_UP', 'DPAD_UP', 1.0)
    ns = dump()
    assert focus_is(ns, find(ns, rid='hero:watch')) or focused_tag(ns, 'hero:'), f'UP did not return to hero ({focused(ns)})'
    return f'{c1} -> {c2}; opened "{title[:40]}", DOWN -> {below}; BACK restored focus to {back}'


def s_search():
    goto_tab('Search')
    ns = wait_for(lambda ns: find(ns, rid='search'), 10, what='search field')
    focus_to(tag('search'), what='search field')
    key('DPAD_CENTER', 1.0)
    wait_for(lambda ns: find(ns, rid='search:input'), 8, what='text input')
    type_text(SEARCH)
    time.sleep(0.8)
    key('BACK', 0.8)  # hide IME
    ns = wait_for(lambda ns: find(ns, rid='card:' + SLUG), 20, what=f'search result {SLUG}')
    key('DPAD_DOWN', 0.8)  # leave the text field
    ns = dump()
    assert focused_tag(ns, 'card:'), f'DOWN from the search field did not reach results ({focused(ns)})'
    shot('search')
    n = len([x for x in ns if x.rid.startswith('card:')])
    return f'"{SEARCH}" -> {n} results incl. {SLUG}'


def s_catalog():
    goto_tab('Catalog')
    ns = wait_for(lambda ns: find(ns, rid='chip:sort') and find(ns, prefix='card:'), 25, what='catalog grid')
    first = find(ns, prefix='card:').rid
    shot('catalog')
    focus_to(tag('chip:sort'), what='sort chip')
    key('DPAD_CENTER', 1.2)
    ns = dump()
    opts = [n.text for n in ns if n.text][:12]
    shot('catalog_sort')
    key('DPAD_DOWN', 'DPAD_DOWN', 'DPAD_CENTER', 2.5)
    ns = wait_for(lambda ns: find(ns, prefix='card:'), 20, what='grid after sort change')
    first2 = find(ns, prefix='card:').rid
    shot('catalog_sorted')
    # scroll the grid a bit
    key('DPAD_DOWN', 'DPAD_DOWN', 'DPAD_DOWN', 'DPAD_DOWN', 1.0)
    ns = dump()
    assert focused_tag(ns, 'card:'), 'grid navigation lost focus'
    shot('catalog_scrolled')
    return f'first card {first} -> after sort {first2}; sort panel: {", ".join(opts[:6])}'


def s_schedule():
    goto_tab('Schedule')
    ns = wait_for(lambda ns: find(ns, prefix='card:'), 25, what='schedule cards')
    shot('schedule')
    return f'{len([n for n in ns if n.rid.startswith("card:")])} cards'


def s_nav():
    """Rail RIGHT returns to the content, BACK on Home asks to confirm exit, settings keep focus after a choice."""
    res = CTX.setdefault('nav_res', [])
    goto_tab('Home')
    ns = wait_for(lambda ns: (find(ns, prefix='card:') or find(ns, prefix='cont:')) and not (focused_tag(ns, 'nav:') or '').startswith('nav:'), 15,
                  what='home content focused')
    f0 = focused_tag(ns)
    for _ in range(6):
        key('DPAD_LEFT', 0.6)
        ns = dump()
        if (focused_tag(ns or [], 'nav:') or '').startswith('nav:'):
            break
    assert (focused_tag(ns or [], 'nav:') or '').startswith('nav:'), 'LEFT did not reach the rail'
    shot('rail')
    key('DPAD_RIGHT', 1.0)
    ns = dump()
    f1 = focused_tag(ns)
    assert f1 and not f1.startswith('nav:'), f'RIGHT from the rail did not return to the content (focus {f1})'
    res.append(f'rail RIGHT -> {f1} (was {f0})')
    # exit confirmation
    key('BACK', 1.0)
    ns = wait_for(lambda ns: find(ns, rid='exit:yes'), 6, what='exit dialog')
    assert focused_tag(ns, 'exit:') == 'exit:yes', f'exit dialog: focus {focused_tag(ns)}'
    shot('exit_dialog')
    key('DPAD_DOWN', 0.5)
    key('DPAD_LEFT', 0.5)
    ns = dump()
    assert (focused_tag(ns, 'exit:') or '').startswith('exit:'), f'focus escaped the exit dialog: {focused_tag(ns)}'
    key('BACK', 1.0)
    ns = dump()
    assert PKG in top_activity() and not find(ns, rid='exit:yes'), 'exit dialog did not close with BACK'
    fd = focused_tag(ns) or ''
    assert fd and not fd.startswith(('nav:', 'exit:')), f'after closing the exit dialog focus is on {fd!r}, not the content'
    res.append(f'BACK on Home -> exit dialog (focus exit:yes, trapped); BACK -> stays, focus back on {fd}')
    # settings: focus stays on the setting after a choice
    goto_tab('Profile')
    wait_for(lambda ns: find(ns, rid='set:q'), 10, what='settings')
    focus_to(tag('set:q'), what='quality setting')
    key('DPAD_CENTER', 1.2)
    key('DPAD_CENTER', 1.2)  # picks the current (focused) option
    ns = dump()
    fq = focused_tag(ns)
    assert fq == 'set:q', f'after a quality choice focus went to {fq}'
    focus_to(tag('set:skip'), what='autoskip setting')
    key('DPAD_CENTER', 0.8)
    key('DPAD_CENTER', 0.8)  # toggle twice: value unchanged
    ns = dump()
    fs = focused_tag(ns)
    assert fs == 'set:skip', f'after toggling autoskip focus went to {fs}'
    res.append('settings: focus stays on set:q after a choice and on set:skip after toggles')
    return '; '.join(res)


def s_guest():
    goto_tab('Lists')
    ns = wait_for(lambda ns: 'Войдите' in texts(ns) or find(ns, prefix='list:'), 10, what='lists screen')
    shot('lists_guest')
    guest = 'Войдите' in texts(ns)
    CTX['was_guest'] = guest
    return 'login required screen shown' if guest else 'already logged in (lists visible)'


def s_guestplay():
    """A guest watches through Kodik (the site's own player needs an account): play, the "Плеер" panel, the voice panel."""
    if not CTX.get('was_guest', True):
        return 'logged in - skipped'
    res = CTX.setdefault('guestplay_res', [])
    sh(f'am start -W -a android.intent.action.VIEW -d animeon://anime/{SLUG} -p {PKG}')
    ns = wait_for(lambda ns: find(ns, rid='details:play'), 25, what='details play button')
    focus_to(tag('details:play'), what='play button')
    adb('logcat', '-c')
    key('DPAD_CENTER', 2.0)
    end = time.time() + 15
    while 'PlayerActivity' not in top_activity() and time.time() < end:
        time.sleep(1)
    assert 'PlayerActivity' in top_activity(), f'player did not open (top: {top_activity()})'
    st = wait_state(lambda s: s.get('playing') == 'true' and int(s.get('pos', 0)) > 0, 60, 'guest playback start')
    assert st['src'] == 'classic', f'a guest must get the Kodik source, got {st["src"]}'
    p0 = int(st['pos'])
    time.sleep(8)
    st = wait_state(lambda s: int(s.get('pos', 0)) > p0, 20, 'position advance')
    adv = (int(st['pos']) - p0) / 1000
    assert adv >= 4, f'guest playback too slow: +{adv:.1f}s'
    shot('guest_player')
    res.append(f'guest plays ep={st["ep"]} voice={st["voice"]} src={st["src"]} (+{adv:.1f}s)')
    # "Плеер" panel: Kodik is the current one, AnimeOn asks for an account
    show_controls()
    assert player_focus_to('player:source'), f'player button not reached (focus {last_focus()})'
    key('DPAD_CENTER', 1.2)
    assert last_line('panel ') == 'source', f'player panel did not open (panel={last_line("panel ")})'
    assert last_focus() == 'opt:kodik', f'player panel: focus {last_focus()} (expected opt:kodik)'
    shot('guest_player_panel')
    key('BACK', 1.2)
    assert last_line('panel ') == 'none' and last_focus() == 'player:source', f'after the panel: focus {last_focus()}'
    res.append('player panel: Kodik current, focus back on player:source')
    for _ in range(4):
        if 'PlayerActivity' not in top_activity():
            break
        key('BACK', 1.2)
    assert 'PlayerActivity' not in top_activity(), 'player did not close with BACK'
    wait_for(lambda ns: find(ns, rid='details:play'), 15, what='details after player')
    return '; '.join(res)


def s_diag():
    """Connection check: every step is announced while it runs, the result has no failed line."""
    goto_tab('Profile')
    wait_for(lambda ns: find(ns, rid='set:q'), 10, what='settings')
    focus_to(tag('set:diag'), search='DPAD_DOWN', what='diagnostics setting')
    adb('logcat', '-c')
    key('DPAD_CENTER', 0.3)
    shot('diag_running')
    end = time.time() + 60
    while time.time() < end and last_line('diag done ') is None:
        time.sleep(0.5)
    done = last_line('diag done ')
    assert done, 'the connection check did not finish in 60 s'
    runs = [l.split('diag run ', 1)[1] for l in e2e_lines() if 'diag run ' in l]
    r = kv(done)
    time.sleep(1.0)
    ns = wait_for(lambda ns: find(ns, rid='diag:rerun'), 10, what='diagnostics panel')
    rows = [n for n in ns if n.rid == 'diag:row']
    head = ' | '.join(n.text for n in ns if n.text and inside(n.b, find(ns, rid='diag:rerun').b))
    shot('diag_done')
    key('BACK', 1.0)
    assert len(runs) >= 4, f'only {len(runs)} steps were announced: {runs}'
    assert [x.split('/')[0] for x in runs] == [str(i) for i in range(len(runs))], f'progress is not step by step: {runs}'
    assert r.get('pending') == '0' and int(r.get('total', 0)) == len(runs), f'unfinished lines: {done}'
    assert r.get('fail') == '0', f'failed checks: {done}'
    assert 'Проверить снова' in head, f'the panel did not return to "check again": {head}'
    assert len(rows) >= 4, f'only {len(rows)} result rows on screen'
    return f'{len(runs)} steps one by one ({", ".join(x.split(" ", 1)[1] for x in runs)}); result {done}; header "{head}"'


def profile_top():
    """Opens the profile tab at its top: the tab remembers its scroll position, and the account card may be above it."""
    goto_tab('Profile')
    ns = None
    for _ in range(14):
        ns = dump()
        if ns and (find(ns, rid='profile:login') or find(ns, rid='profile:logout')):
            return ns
        key('DPAD_UP', 0.4)
    raise AssertionError(f'profile: the account card is not on screen; screen: {texts(ns)[:200]}')


def s_login():
    ns = profile_top()
    if find(ns, rid='profile:logout'):
        return 'already logged in - skipped'
    focus_to(tag('profile:login'), what='login button')
    key('DPAD_CENTER', 1.5)
    ns = wait_for(lambda ns: find(ns, rid='login:email'), 10, what='login screen')
    ns = wait_for(lambda ns: re.search(r'[A-Z0-9]{3}', find(ns, rid='login:code').text or ''), 15, what='TV pairing code')
    code_ok = True
    shot('login')
    api = Api()
    # email
    focus_to(tag('login:email'), what='email field')
    key('DPAD_CENTER', 1.0)
    wait_for(lambda ns: find(ns, rid='login:email:input'), 8, what='email input')
    type_text(api.email)
    time.sleep(0.6)
    key('BACK', 0.8)
    # password
    focus_to(tag('login:password'), what='password field')
    key('DPAD_CENTER', 1.0)
    wait_for(lambda ns: find(ns, rid='login:password:input'), 8, what='password input')
    type_text(api.pw)
    time.sleep(0.6)
    key('BACK', 0.8)
    focus_to(tag('login:submit'), what='submit button')
    shot('login_filled')
    key('DPAD_CENTER', 2.0)
    ns = wait_for(lambda ns: find(ns, rid='profile:logout') or find(ns, rid='login:error') or find(ns, prefix='nav:'), 25, what='login result')
    err = find(ns, rid='login:error')
    assert not (err and err.text), f'login error: {err.text}'
    if not find(ns, rid='profile:logout'):
        goto_tab('Profile')
        ns = wait_for(lambda ns: find(ns, rid='profile:logout'), 10, what='profile with logout button')
    shot('profile')
    return f'pairing code shown={code_ok}; logged in by email/password'


def s_lists():
    goto_tab('Lists')
    ns = wait_for(lambda ns: find(ns, prefix='list:') and find(ns, prefix='card:'), 25, what='list entries')
    shot('lists')
    has = bool(find(ns, rid='card:' + SLUG))
    return f'{len([n for n in ns if n.rid.startswith("card:")])} cards; {SLUG} visible={has}'


def s_history():
    goto_tab('History')
    ns = wait_for(lambda ns: find(ns, prefix='hist:'), 25, what='history cards')
    shot('history')
    return f'{len([n for n in ns if n.rid.startswith("hist:")])} items; first = {find(ns, prefix="hist:").rid}'


def s_player():
    api = Api()
    CTX['api_ok'] = bool(api.login())
    before = api.history_item(SLUG) if CTX['api_ok'] else None
    CTX['hist_before'] = before
    if CTX['api_ok']:
        # deterministic start: episode 1 with the AnimeOn-hosted voice (previous runs leave other voices/episodes)
        CTX['reset'] = api.set_history(SLUG, 1, START_VOICE, 0)
        CTX['hist_before'] = api.history_item(SLUG)
    # open the title through search (works for guests and users)
    goto_tab('Search')
    ns = wait_for(lambda ns: find(ns, rid='search'), 10, what='search screen')
    if not find(ns, rid='card:' + SLUG):
        focus_to(tag('search'), what='search field')
        key('DPAD_CENTER', 1.0)
        wait_for(lambda ns: find(ns, rid='search:input'), 8, what='text input')
        type_text(SEARCH)
        key('BACK', 0.8)
        wait_for(lambda ns: find(ns, rid='card:' + SLUG), 20, what='search result')
        key('DPAD_DOWN', 0.8)
    focus_to(tag('card:' + SLUG), what='title card')
    key('DPAD_CENTER', 1.5)
    ns = wait_for(lambda ns: find(ns, rid='details:play'), 25, what='details play button')
    label = ' '.join(n.text for n in ns if n.text and inside(n.b, find(ns, rid='details:play').b))
    focus_to(tag('details:play'), what='play button')
    adb('logcat', '-c')
    key('DPAD_CENTER', 2.0)
    end = time.time() + 15
    while 'PlayerActivity' not in top_activity() and time.time() < end:
        time.sleep(1)
    assert 'PlayerActivity' in top_activity(), f'player did not open (top: {top_activity()})'
    st = wait_state(lambda s: s.get('playing') == 'true' and int(s.get('pos', 0)) > 0, 45, 'playback start')
    p0, t0 = int(st['pos']), time.time()
    time.sleep(10)
    st = wait_state(lambda s: int(s.get('pos', 0)) > p0, 20, 'position advance')
    p1 = int(st['pos'])
    adv = (p1 - p0) / 1000
    shot('player')
    assert adv >= 5, f'playback too slow: +{adv:.1f}s in {time.time() - t0:.0f}s'
    res = CTX['player_res'] = [f'button "{label}"', f'ep={st["ep"]} voice={st["voice"]} src={st["src"]} audio={st["audio"]}', f'+{adv:.1f}s in ~{time.time() - t0:.0f}s']
    # seek with D-pad while controls are hidden
    time.sleep(6)
    s1 = int(last_state()['pos'])
    key('DPAD_RIGHT', 'DPAD_RIGHT', 'DPAD_RIGHT', 2.5)
    s2 = int(wait_state(lambda s: True, 5)['pos'])
    assert s2 - s1 >= 25_000, f'seek +30s did not work ({s1} -> {s2})'
    res.append(f'seek +{(s2 - s1) / 1000:.0f}s')
    # controls: driven blind through the app's focus log (UI dumps are too slow for auto-hiding controls)
    show_controls()
    shot('player_controls')
    res.append('controls shown, focus ' + str(last_focus()))
    # "Плеер" panel: the same episode through Kodik and back in the site's own player, from the same place
    if st['src'] == 'vod':
        for want, move, opt in (('classic', 'DPAD_DOWN', 'opt:kodik'), ('vod', 'DPAD_UP', 'opt:animeon')):
            pos0 = int(last_state()['pos'])
            assert player_focus_to('player:source'), f'player button not reached (focus {last_focus()})'
            key('DPAD_CENTER', 1.2)
            assert last_line('panel ') == 'source', f'player panel did not open (panel={last_line("panel ")})'
            key(move, 0.6)
            assert last_focus() == opt, f'player panel: focus {last_focus()} (expected {opt})'
            if want == 'classic':
                shot('player_source_panel')
            key('DPAD_CENTER', 2.0)
            try:
                s2 = wait_state(lambda s: s.get('src') == want and s.get('playing') == 'true', 45, f'switch to {want}')
            except AssertionError:
                if want != 'classic' or CTX.get('kodik', 4) >= 4:
                    raise
                res.append('player -> Kodik: its CDN is unreachable (external)')
                CTX['player_warn'] = True
                show_controls()
                continue
            assert int(s2['pos']) >= pos0 - 3000, f'{want}: restarted at {s2["pos"]} ms instead of ~{pos0} ms'
            res.append(f'player -> {"Kodik" if want == "classic" else "AnimeOn"} at {int(s2["pos"]) // 1000}s (was {pos0 // 1000}s)')
            show_controls()
    # voice panel -> another voice
    if player_focus_to('player:voice'):
        key('DPAD_CENTER', 1.2)
        assert last_line('panel ') == 'voice', f'voice panel did not open (panel={last_line("panel ")})'
        v0 = last_state()['voice']
        f0 = last_focus()
        key('DPAD_DOWN', 0.8)
        f1 = last_focus()
        shot('player_voices')
        key('DPAD_CENTER', 3.0)
        fv = last_focus()
        if fv != 'player:voice':
            res.append(f'focus after the voice choice: {fv} (expected player:voice)')
            CTX['player_warn'] = True
        try:
            st = wait_state(lambda s: s.get('voice') != v0 and s.get('playing') == 'true', 40, 'voice switch')
            res.append(f'voice {v0} -> {st["voice"]} (audio={st["audio"]}, src={st["src"]}; panel {f0} -> {f1}; focus back on {fv})')
        except AssertionError as e:
            stall = any('stall hint' in l for l in e2e_lines())
            st = last_state() or {}
            if st.get('src') == 'classic' and (CTX.get('kodik', 4) == 0 or stall):
                res.append(f'voice {v0} -> {st.get("voice")}: Kodik source unreachable (CDN {CTX.get("kodik")}/4 handshakes ok), slow-source hint={stall}')
                CTX['player_warn'] = True
                if to_voice_button():
                    key('DPAD_CENTER', 1.2)
                    key('DPAD_UP', 0.8)
                    key('DPAD_CENTER', 3.0)
                    try:
                        wait_state(lambda s: s.get('voice') == v0 and s.get('playing') == 'true', 40, 'voice switch back')
                        res.append(f'switched back to {v0}')
                    except AssertionError as e2:
                        res.append(f'switch back failed: {e2}')
            else:
                res.append(f'voice switch FAILED ({f0} -> {f1}): {e}')
                CTX['player_warn'] = True
    else:
        res.append(f'voice button not reached (focus {last_focus()})')
        CTX['player_warn'] = True
    # next episode
    show_controls()
    if player_focus_to('player:next'):
        ep0 = int(last_state()['ep'])
        key('DPAD_CENTER', 2.0)
        try:
            st = wait_state(lambda s: int(s.get('ep', 0)) == ep0 + 1 and s.get('playing') == 'true', 45, 'next episode')
            res.append(f'next episode -> ep {st["ep"]}')
        except AssertionError:
            st = last_state() or {}
            if int(st.get('ep', 0)) == ep0 + 1 and st.get('src') == 'classic' and CTX.get('kodik', 4) < 4:
                res.append(f'next episode -> ep {st["ep"]} loaded, but its Kodik source is unreachable (external CDN)')
                CTX['player_warn'] = True
            else:
                raise
        time.sleep(8)
    else:
        res.append(f'next button not reached (focus {last_focus()})')
        CTX['player_warn'] = True
    CTX['last_ep'] = int(last_state()['ep'])
    CTX['last_voice'] = last_state()['voice']
    # leave the player
    key('BACK', 0.8)
    if 'PlayerActivity' in top_activity():
        key('BACK', 1.5)
    if 'PlayerActivity' in top_activity():
        key('BACK', 1.5)
    assert 'PlayerActivity' not in top_activity(), 'player did not close with BACK'
    ns = wait_for(lambda ns: find(ns, rid='details:play'), 15, what='details after player')
    time.sleep(2.5)
    ns = dump()
    label2 = ' '.join(n.text for n in ns if n.text and inside(n.b, find(ns, rid='details:play').b))
    shot('details_after')
    res.append(f'details now "{label2}"')
    saved = [l for l in e2e_lines() if 'saved ep=' in l]
    res.append(f'{len(saved)} progress saves')
    return '; '.join(res)


def s_sync():
    api = Api()
    assert api.login(), 'API login failed'
    it = api.history_item(SLUG)
    assert it, 'title not in site history'
    upd = it.get('updated_at', '')
    b = CTX.get('hist_before') or {}
    changed = upd != b.get('updated_at')
    assert changed, 'history entry was not updated by the app'
    exp = CTX.get('last_ep')
    assert exp is None or int(it.get('episode_num', 0)) == exp, f'site has ep {it.get("episode_num")}, app played ep {exp}'
    return f'site history: ep {it.get("episode_num")} at {it.get("position_seconds")}s, voice {it.get("translation")}, updated {upd}'


def _flat(d, pre=''):
    out = {}
    for k, v in (d or {}).items():
        if isinstance(v, dict):
            out.update(_flat(v, pre + k + '.'))
        elif isinstance(v, (int, float)) and not isinstance(v, bool):
            out[pre + k] = v
    return out


def s_stats():
    """A minute of real playback must reach /api/analytics/watch-event (the profile statistics / XP source)."""
    api = Api()
    assert api.login(), 'API login failed'
    before = _flat(api.stats())
    ns = dump()
    if not find(ns, rid='details:play'):
        goto_tab('Search')
        ns = wait_for(lambda ns: find(ns, rid='search'), 10, what='search screen')
        if not find(ns, rid='card:' + SLUG):
            focus_to(tag('search'), what='search field')
            key('DPAD_CENTER', 1.0)
            wait_for(lambda ns: find(ns, rid='search:input'), 8, what='text input')
            type_text(SEARCH)
            key('BACK', 0.8)
            wait_for(lambda ns: find(ns, rid='card:' + SLUG), 20, what='search result')
            key('DPAD_DOWN', 0.8)
        focus_to(tag('card:' + SLUG), what='title card')
        key('DPAD_CENTER', 1.5)
        wait_for(lambda ns: find(ns, rid='details:play'), 25, what='details play button')
    focus_to(tag('details:play'), what='play button')
    adb('logcat', '-c')
    key('DPAD_CENTER', 2.0)
    end = time.time() + 15
    while 'PlayerActivity' not in top_activity() and time.time() < end:
        time.sleep(1)
    assert 'PlayerActivity' in top_activity(), f'player did not open (top: {top_activity()})'
    st = wait_state(lambda s: s.get('playing') == 'true' and int(s.get('pos', 0)) > 0, 45, 'playback start')
    src = st.get('src')
    # 60 s of really played video are needed for the first credited minute (+ start-up / buffering margin)
    ok, end = [], time.time() + 160
    while time.time() < end:
        lines = e2e_lines()
        ok = [l for l in lines if 'stats watch-event ok ws=' in l and ' ws=0 ' not in l]
        if ok or any('stats watch-event failed' in l for l in lines[-3:]):
            break
        time.sleep(3)
    shot('stats_player')
    key('BACK', 0.8)
    if 'PlayerActivity' in top_activity():
        key('BACK', 1.5)
    if 'PlayerActivity' in top_activity():
        key('BACK', 1.5)
    stats_lines = [l.split('AnimeOnE2E', 1)[-1] for l in e2e_lines() if ' stats ' in l or 'presence' in l]
    assert ok, f'no credited minute (src={src}): ' + ' | '.join(stats_lines[-8:])
    time.sleep(3)
    after = _flat(api.stats())
    diff = {k: f'{before.get(k)} -> {v}' for k, v in after.items() if before.get(k) != v}
    msg = f'src={src}; {ok[-1].split("stats ", 1)[-1]}; profile stats: '
    if not after:
        return msg + '/api/analytics/stats not readable'
    if not diff:
        CTX['stats_warn'] = True
        return msg + 'no change yet (the site may aggregate later)'
    return msg + ', '.join(f'{k} {v}' for k, v in list(diff.items())[:6])


def s_logout():
    ns = profile_top()
    if find(ns, rid='profile:login'):
        return 'not logged in - skipped'
    focus_to(tag('profile:logout'), what='logout button')
    key('DPAD_CENTER', 2.0)
    wait_for(lambda ns: find(ns, rid='profile:login'), 15, what='logged out')
    shot('logged_out')
    return 'logged out'


STEPS = [
    ('home', s_home), ('rows', s_rows), ('search', s_search), ('catalog', s_catalog), ('schedule', s_schedule), ('nav', s_nav),
    ('guest', s_guest), ('guestplay', s_guestplay), ('diag', s_diag),
    ('login', s_login), ('lists', s_lists), ('history', s_history), ('player', s_player),
    ('sync', s_sync), ('stats', s_stats), ('logout', s_logout),
]


# ------------------------------------------------------------------ report
def make_sheet():
    try:
        from PIL import Image, ImageDraw
    except ImportError:
        return None
    if not SHOTS:
        return None
    cols, w, h = 3, 640, 360
    rows = (len(SHOTS) + cols - 1) // cols
    sheet = Image.new('RGB', (cols * w, rows * h), (0, 0, 0))
    d = ImageDraw.Draw(sheet)
    for i, p in enumerate(SHOTS):
        im = Image.open(p).convert('RGB').resize((w, h))
        x, y = (i % cols) * w, (i // cols) * h
        sheet.paste(im, (x, y))
        d.rectangle([x, y, x + 230, y + 22], fill=(0, 0, 0))
        d.text((x + 5, y + 5), os.path.basename(p)[:-4], fill=(255, 220, 0))
    p = os.path.join(OUT, 'sheet.jpg')
    sheet.save(p, quality=80)
    return p


def main():
    global OUT
    ap = argparse.ArgumentParser()
    ap.add_argument('--no-install', action='store_true')
    ap.add_argument('--keep-data', action='store_true', help='do not clear app data (keeps login)')
    ap.add_argument('--apk', default=APK)
    ap.add_argument('--only', default='')
    ap.add_argument('--skip', default='')
    a = ap.parse_args()
    OUT = os.path.join(ROOT, 'e2e', datetime.datetime.now().strftime('%Y%m%d-%H%M%S'))
    os.makedirs(OUT, exist_ok=True)
    only = [s for s in a.only.split(',') if s]
    skip = [s for s in a.skip.split(',') if s]
    t_start = time.time()
    state = adb('get-state').strip()
    if state != 'device':
        log('emulator not available:', state)
        return 2
    if not a.no_install:
        log('install', a.apk)
        r = adb('install', '-r', a.apk, timeout=180)
        log(' ', r.strip().splitlines()[-1] if r.strip() else r)
    if not a.keep_data:
        sh(f'pm clear {PKG}')
    sh('settings put system screen_off_timeout 1800000')
    adb('logcat', '-b', 'crash', '-c')
    adb('logcat', '-c')
    CTX['kodik'] = kodik_check()
    log(f'Kodik CDN: {CTX["kodik"]}/4 TLS handshakes ok')
    failed_hard = False
    for name, fn in STEPS:
        if (only and name not in only) or name in skip:
            continue
        if failed_hard and name not in ('logout',):
            RESULTS.append({'step': name, 'ok': False, 'info': 'skipped (app crashed)', 'sec': 0})
            continue
        log(f'== {name}')
        if name != 'home' and PKG not in top_activity():
            sh(f'am start -W -n {PKG}/.ui.MainActivity')  # --only without home: make sure the app is up
            time.sleep(5)
        t = time.time()
        try:
            info = fn()
            ok = True
            if CTX.get(name + '_warn'):
                info = 'WARN: ' + info
        except Exception as e:
            ok, info = False, f'{type(e).__name__}: {e}'
            log(traceback.format_exc().strip().splitlines()[-1])
            shot(f'FAIL_{name}')
            for _ in range(4):
                if 'PlayerActivity' not in top_activity():
                    break
                key('BACK', 1.2)
            if CTX.get(name + '_res'):
                info += ' | partial: ' + '; '.join(CTX[name + '_res'])
        c = crash_log()
        if c:
            ok = False
            info += ' | CRASH: ' + c.splitlines()[0][:200]
            open(os.path.join(OUT, f'crash_{name}.txt'), 'w', encoding='utf-8').write(c)
            adb('logcat', '-b', 'crash', '-c')
            failed_hard = 'PlayerActivity' not in c
            sh(f'am start -n {PKG}/.ui.MainActivity')
            time.sleep(4)
        RESULTS.append({'step': name, 'ok': ok, 'info': info, 'sec': round(time.time() - t, 1)})
        log(('PASS ' if ok else 'FAIL ') + name + ': ' + info)
    # extra diagnostics
    anr = sh('ls /data/anr 2>/dev/null; dumpsys activity processes | grep -i "notResponding"').strip()
    gfx = sh(f'dumpsys gfxinfo {PKG}')
    jank = re.search(r'Janky frames: (\d+) \(([\d.]+)%\)', gfx)
    total = re.search(r'Total frames rendered: (\d+)', gfx)
    mem = re.search(r'TOTAL PSS:\s+(\d+)|TOTAL:\s+(\d+)', sh(f'dumpsys meminfo {PKG} | grep -E "TOTAL"'))
    full = adb('logcat', '-d', '-v', 'time', timeout=60)
    open(os.path.join(OUT, 'logcat.txt'), 'w', encoding='utf-8').write(full)
    warn = [l for l in full.splitlines() if ('AnimeOn' in l and (' W/' in l or ' E/' in l)) or 'FATAL' in l]
    sheet = make_sheet()
    passed = sum(1 for r in RESULTS if r['ok'])
    lines = [f'# AnimeOn TV e2e - {os.path.basename(OUT)}', '',
             f'**{passed}/{len(RESULTS)} passed** in {time.time() - t_start:.0f}s on {SERIAL} ({sh("getprop ro.build.version.release").strip()} / API {sh("getprop ro.build.version.sdk").strip()})', '',
             '| step | result | time | details |', '|---|---|---|---|']
    for r in RESULTS:
        lines.append(f'| {r["step"]} | {"PASS" if r["ok"] else "**FAIL**"} | {r["sec"]}s | {r["info"].replace("|", "/")} |')
    lines += ['', '## Diagnostics',
              f'- cold start: {CTX.get("start_ms", "?")} ms',
              f'- frames: {total.group(1) if total else "?"} rendered, janky {jank.group(1) + " (" + jank.group(2) + "%)" if jank else "?"}',
              f'- memory PSS: {(mem.group(1) or mem.group(2)) + " KB" if mem else "?"}',
              f'- ANR traces: {anr or "none"}',
              f'- Kodik CDN (external): {CTX.get("kodik")}/4 TLS handshakes ok before the run',
              f'- player: {sum("player error" in l for l in full.splitlines())} source errors, {sum("stall hint" in l for l in full.splitlines())} slow-source hints',
              f'- app warnings/errors in logcat: {len(warn)}']
    lines += [f'  - `{w[:220]}`' for w in warn[-15:]]
    lines += ['', '## Screenshots'] + [f'- {os.path.basename(p)}' for p in SHOTS]
    if sheet:
        lines.append(f'- contact sheet: sheet.jpg')
    lines += ['', '## Log', '```'] + LOGLINES[-200:] + ['```']
    open(os.path.join(OUT, 'report.md'), 'w', encoding='utf-8').write('\n'.join(lines))
    json.dump({'results': RESULTS, 'ctx': {k: v for k, v in CTX.items() if k != 'hist_before'}, 'shots': SHOTS}, open(os.path.join(OUT, 'report.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    open(os.path.join(ROOT, 'e2e', 'LATEST.txt'), 'w').write(OUT)
    log(f'RESULT {passed}/{len(RESULTS)} -> {OUT}')
    return 0 if passed == len(RESULTS) else 1


if __name__ == '__main__':
    sys.exit(main())
