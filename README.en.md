<p align="center">
  <img src="docs/media/banner.png" width="100%" alt="AnimeON TV — anime on the big screen">
</p>

<h1 align="center">AnimeON TV</h1>

<p align="center">
  An <a href="https://animeon.cc">AnimeON</a> client for Android TV and Google TV.<br>
  Catalog, dubs and subtitles, lists, history and watch parties —<br>
  all driven by a regular TV remote.
</p>

<p align="center">
  <a href="https://github.com/Kw3nty/animeon-tv/releases/latest"><img alt="Download APK" src="https://img.shields.io/badge/Download-APK-2ea44f?style=for-the-badge&logo=android&logoColor=white"></a>
</p>

<p align="center">
  <a href="https://github.com/Kw3nty/animeon-tv/releases/latest"><img alt="Version" src="https://img.shields.io/github/v/release/Kw3nty/animeon-tv?label=version&color=7c4dff"></a>
  <a href="https://github.com/Kw3nty/animeon-tv/actions/workflows/build.yml"><img alt="Build" src="https://github.com/Kw3nty/animeon-tv/actions/workflows/build.yml/badge.svg"></a>
  <img alt="Android TV 6.0+" src="https://img.shields.io/badge/Android%20TV-6.0%2B-3DDC84?logo=androidtv&logoColor=white">
  <img alt="Kotlin 2.0" src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white">
  <img alt="Compose for TV" src="https://img.shields.io/badge/Compose%20for%20TV-1.0-4285F4?logo=jetpackcompose&logoColor=white">
  <img alt="Media3" src="https://img.shields.io/badge/Media3-1.8-FF6F00">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-blue"></a>
  <img alt="No ads or trackers" src="https://img.shields.io/badge/ads%20%26%20trackers-none-success">
  <a href="#support-the-project"><img alt="Donate: USDT" src="https://img.shields.io/badge/Donate-USDT-26A17B?logo=tether&logoColor=white"></a>
</p>

<p align="center">
  <a href="README.md">Русский</a> · <b>English</b> · <a href="CHANGELOG.md">Changelog</a> · <a href="docs/FEATURES.md">All features (RU)</a> · <a href="docs/ARCHITECTURE.md">Architecture (RU)</a>
</p>

<p align="center">
  <img src="docs/media/demo.gif" width="720" alt="Remote navigation: home, catalog, schedule, title page and starting an episode">
</p>

> [!NOTE]
> This is an unofficial client. The app does not host or distribute any video: it shows the catalog and sources of animeon.cc the same way a browser does. You can watch without logging in — through the Kodik player; the AnimeOn player, lists, history, ratings and watch parties require an AnimeON account. The interface is in Russian, like the site itself.

## Contents

- [Features](#features)
- [Screenshots](#screenshots)
- [Installation](#installation)
- [Remote control](#remote-control)
- [How it works](#how-it-works)
- [Privacy](#privacy)
- [Building from source](#building-from-source)
- [FAQ](#faq)
- [Contributing](#contributing)
- [Support the project](#support-the-project)
- [License](#license)

## Features

### 🏠 Home
- featured banner from the site, Continue watching with per-episode progress, and curated rows;
- a Watch Next row and an “AnimeOn TV” channel right on the Android TV home screen;
- pressing the current menu item again scrolls the screen back to the top.

### 🔎 Search, catalog, schedule
- search by title in Russian, English or Japanese, plus a “Popular now” row;
- voice search: the remote’s mic or search button opens it right inside the app;
- Android TV global search finds titles from the app, and `animeon://anime/<slug>` links open the right title;
- catalog with sorting and filters by genre, year, status and type;
- “Random anime” and “Picked for you” based on your lists and history;
- release schedule for new episodes.

### 📄 Title page
- description, ratings, genres and airing status;
- add to lists, move between lists or remove, plus your own rating;
- franchise timeline: seasons, movies and OVAs in release order;
- screenshots and trailer;
- “Watch together”: rooms already watching this title, or a new room with your choice of episode, dub and access.

### ▶️ Player
- Media3 / ExoPlayer with HLS; Episodes, Dub, Player, Subtitles, Quality and Speed panels;
- two players: AnimeOn (the site's own player, after login) and Kodik (works without an account) — chosen in settings or right while watching;
- remembers your favorite dubs and resumes where you left off; progress syncs with the site;
- auto-skip of openings and endings, next-episode countdown with “Watch now” and “Cancel”;
- remote media keys: ±30 s seeking, previous and next episode;
- if a source is slow, a hint to switch the dub, and an error screen with Retry, Other dub and Log in.

### 📚 Lists and history
- “My lists” by status, just like on the site, synced with your account;
- colored list marks on posters (Watching, Planned, Completed, On hold, Dropped) in the catalog, search and on Home;
- long-press OK on a card for a menu: open, move to another list, remove;
- watch history with per-episode progress.

### 👥 Watch together
- synchronized viewing with friends: pause, seek and episode changes happen for everyone at once;
- shared chat, reactions and stickers;
- public and private rooms, joining by room code and invite code, “Already watching” and the “AnimeOn shared stream”;
- choose who controls playback, plus auto-advance to the next episode.

### 👤 Profile and settings
- log in with a QR code from your phone, or with email and password;
- default player, auto-skip, auto-next, quality and subtitles;
- site mirror selection and built-in connection diagnostics with step-by-step progress.

### ⚡ Fast even on weak TVs
- R8 and resource shrinking: the APK is under 5 MB;
- a held remote key never outruns rendering — focus doesn’t “fly away”, and the grid recycles cards;
- a lite mode for low-memory or slow-CPU TVs;
- cancellable requests and race protection during fast navigation.

A detailed walkthrough of every screen (in Russian) is in [docs/FEATURES.md](docs/FEATURES.md).

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="docs/media/screens/home.jpg" alt="Home"></td>
    <td width="50%"><img src="docs/media/screens/details.jpg" alt="Title page"></td>
  </tr>
  <tr>
    <td align="center"><b>Home</b> — continue watching and curated rows</td>
    <td align="center"><b>Title page</b> — ratings, description, episodes, lists</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/player.jpg" alt="Player"></td>
    <td width="50%"><img src="docs/media/screens/player-voices.jpg" alt="Dubs"></td>
  </tr>
  <tr>
    <td align="center"><b>Player</b> — episodes, dub, player choice, subtitles, quality, speed</td>
    <td align="center"><b>Dubs</b> — favorites ★ are picked automatically</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/search.jpg" alt="Search"></td>
    <td width="50%"><img src="docs/media/screens/catalog.jpg" alt="Catalog"></td>
  </tr>
  <tr>
    <td align="center"><b>Search</b> — by text or by voice from the remote</td>
    <td align="center"><b>Catalog</b> — 9,500+ titles, filters and sorting</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/schedule.jpg" alt="Schedule"></td>
    <td width="50%"><img src="docs/media/screens/lists.jpg" alt="My lists"></td>
  </tr>
  <tr>
    <td align="center"><b>Schedule</b> — new episodes by day</td>
    <td align="center"><b>My lists</b> — synced with your account</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/history.jpg" alt="History"></td>
    <td width="50%"><img src="docs/media/screens/together.jpg" alt="Together"></td>
  </tr>
  <tr>
    <td align="center"><b>History</b> — progress for every episode</td>
    <td align="center"><b>Together</b> — watch-party rooms and the shared stream</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/player-source.jpg" alt="Player choice"></td>
    <td width="50%"><img src="docs/media/screens/settings-mirror.jpg" alt="Site mirror"></td>
  </tr>
  <tr>
    <td align="center"><b>Player choice</b> — AnimeOn or Kodik; Kodik plays without logging in</td>
    <td align="center"><b>Site mirror</b> — three addresses to pick from, or your own</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/diagnostics-progress.jpg" alt="Connection diagnostics: check in progress"></td>
    <td width="50%"><img src="docs/media/screens/diagnostics.jpg" alt="Connection diagnostics: result"></td>
  </tr>
  <tr>
    <td align="center"><b>Connection diagnostics</b> — step by step: counter, progress bar and spinner</td>
    <td align="center"><b>Check result</b> — an icon and a plain explanation for every step</td>
  </tr>
</table>

<details>
<summary><b>More screenshots</b></summary>
<br>

<table>
  <tr>
    <td width="50%"><img src="docs/media/screens/player-episodes.jpg" alt="Episodes"></td>
    <td width="50%"><img src="docs/media/screens/player-quality.jpg" alt="Quality"></td>
  </tr>
  <tr>
    <td align="center"><b>Episodes</b> — progress and quick jump</td>
    <td align="center"><b>Quality</b> — switch streams on the fly</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/catalog-sort.jpg" alt="Sorting"></td>
    <td width="50%"><img src="docs/media/screens/settings.jpg" alt="Settings"></td>
  </tr>
  <tr>
    <td align="center"><b>Sorting</b> — by popularity, rating, date</td>
    <td align="center"><b>Settings</b> — player, auto-skip, site mirror, diagnostics</td>
  </tr>
</table>

</details>

<p align="center">
  <img src="docs/media/player.gif" width="640" alt="Player: starting an episode, the control bar and picking a dub">
</p>

## Installation

1. Download `AnimeOnTV-<version>.apk` from [Releases](https://github.com/Kw3nty/animeon-tv/releases/latest).
2. Copy it to your TV: via a USB stick, an app like *Send files to TV*, or over the network with `adb`.
3. Open the APK in a file manager and allow installs from unknown sources.
4. Launch **AnimeOn TV** and log in: **Profile → Log in** — the QR code from your phone is the easiest way.

With `adb` from a computer (network debugging enabled on the TV):

```bash
adb connect 192.168.1.50:5555          # your TV's IP
adb install -r AnimeOnTV-1.2.9.apk
```

**Requirements:** Android TV or Google TV on Android 6.0 or newer (API 23+) and a D-pad remote. Voice search needs a remote with a microphone and system speech recognition.

> [!IMPORTANT]
> An update installs over the old version only if both APKs are signed with the same key. If you built the APK yourself, uninstall the Releases version first (and vice versa). Lists, ratings and history live in your account and won't be lost.

## Remote control

| Button | Action |
|---|---|
| ⬆️⬇️⬅️➡️ | move around; in the player ⬅️➡️ seek 10 seconds, ⬆️⬇️ show the control bar |
| **OK** | open, select; in the player — pause and control bar, during an opening — skip it |
| **OK** (hold) | card menu in “My lists”: open, move, remove |
| **Back** | close a panel or go back; focus returns where you came from |
| ⏯️ | pause / play |
| ⏩ ⏪ | seek 30 seconds forward / back |
| ⏭️ ⏮️ | next / previous episode |
| 🎙️ / 🔍 | voice search inside the app |
| **OK** again on the current menu tab | scroll the screen to the top |

## How it works

```mermaid
flowchart LR
  subgraph TV["Android TV"]
    UI["ui/ — screens<br/>Compose for TV"]
    PL["player/ — player and rooms<br/>Media3 ExoPlayer"]
    SYS["Watch Next · channel<br/>global search"]
    DATA["data/ — Repo, Net, Prefs<br/>coroutines + OkHttp"]
    UI --> DATA
    PL --> DATA
    SYS --> DATA
  end
  DATA -- "HTTPS" --> SITE["animeon.cc<br/>pages and API"]
  PL -- "HLS" --> CDN["source video CDNs"]
  UI -- "trailers" --> YT["YouTube"]
```

- **ui/** — Compose for TV screens: side menu, home, search, catalog, schedule, lists, history, Together, profile. Each screen remembers its scroll position and focus.
- **player/** — the Media3 player, episode/dub/subtitle/quality selection, and watch-party rooms.
- **data/** — site and API access, session, settings, network diagnostics.

More in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) (in Russian).

## Privacy

- **No ads, analytics or trackers.** The app doesn't collect or send any data about you.
- **Network:** only animeon.cc and its API, the Kodik player and source video CDNs, and YouTube for trailers. HTTPS only — cleartext traffic is disabled.
- **Permissions:**
  - `INTERNET`, `ACCESS_NETWORK_STATE` — loading the catalog and video;
  - `RECORD_AUDIO` — voice search only, requested on first use;
  - `WAKE_LOCK` — keeps the screen on while watching;
  - `WRITE_EPG_DATA` — the channel and Watch Next row on the Android TV home screen.
- **The session** is stored in the app's private storage; your password is never saved. The last crash log stays on the device.

Found a vulnerability? See [SECURITY.md](SECURITY.md).

## Building from source

You need JDK 17 and the Android SDK (platform 35). The easiest way is to open the project in Android Studio.

```bash
git clone https://github.com/Kw3nty/animeon-tv.git
cd animeon-tv
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # R8 + shrinkResources; unsigned without a key
```

On Windows use `gradlew.bat`. Release signing, project layout and emulator testing are covered in [docs/BUILDING.md](docs/BUILDING.md) (in Russian).

| | |
|---|---|
| Language | Kotlin 2.0 |
| UI | Jetpack Compose + Compose for TV (tv-material 1.0) |
| Player | AndroidX Media3 1.8 (ExoPlayer, HLS) |
| Network | OkHttp 4.12, kotlinx.coroutines |
| Images | Coil 2.7 (+ SVG) |
| Login QR | ZXing |
| Build | Gradle 8.11, AGP 8.7, minSdk 23, targetSdk 35 |

## FAQ

<details>
<summary><b>An episode won't start, or “the source is responding slowly”</b></summary>

Pick another dub: ⬆️ → Dub. Video sources come from the site, and some CDNs are slow at times — the player retries on its own. If that doesn't help, open **Profile → Connection diagnostics** or try another **site mirror**.
</details>

<details>
<summary><b>Can I watch without an account?</b></summary>

Yes. Without logging in, episodes open through the Kodik player — pick a dub that is not marked “нужен вход” (login required). The site's own player (AnimeOn: up to 1080p, switching dubs without a reload), lists, history and watch parties work after login. The default player is set in **Profile → Плеер**, and while watching it is switched with the button next to Dub.
</details>

<details>
<summary><b>How do I log in without a keyboard?</b></summary>

**Profile → Log in → QR code login.** Scan the code with a phone that is already logged in to animeon.cc and confirm. The code is valid for a limited time and refreshes automatically.
</details>

<details>
<summary><b>Voice search doesn't work</b></summary>

You need a remote with a microphone and a system speech recognition service. Some TVs without Google services don't have one — use regular search there. Allow microphone access on first use.
</details>

<details>
<summary><b>The update won't install</b></summary>

Most likely the old and new versions are signed with different keys (for example, one from Releases and one you built yourself). Uninstall the old version and install again — your lists and history stay in your account.
</details>

<details>
<summary><b>Does it work on a phone?</b></summary>

The interface is designed for a TV and a remote. The app will run on a phone, but the animeon.cc website is more convenient there.
</details>

<details>
<summary><b>How do I watch anime with a friend?</b></summary>

On a title page press **Watch together**, or open the **Together** tab → **Create room** and send your friend the room code. They can join from a TV (“Join by code”) or from the website.
</details>

## Contributing

Bug reports, ideas and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). The change history is in [CHANGELOG.md](CHANGELOG.md).

## Support the project

AnimeON TV is free and ad-free. If the app is useful to you, you can support development:

| Network | Address |
|---|---|
| **USDT · TRC-20** (Tron) | `TVGbahTRp8QjrU4pHxrop7VNdQ5xhoTngZ` |
| **USDT · ERC-20** (Ethereum) | `0x3A0a4287A488C6C8BCFBc8e8acD1409b8ffE48E0` |

> [!WARNING]
> Send only USDT and only on the network shown — a transfer on another network will be lost.

Or on the website: **[fbads.fun/#donate](https://fbads.fun/#donate)**. A ⭐ star for the repository helps too.

## License

The code is released under the [MIT](LICENSE) license. Third-party libraries and fonts are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

AnimeON, animeon.cc and anime titles belong to their respective owners. This project is not an official AnimeON app, does not host or distribute video, and is provided “as is”, without warranty of any kind.
