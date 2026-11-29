# Télé

**A live TV, guide and movies & series player for Android TV and Google TV, built for the remote.**

Channels come from a **[Dispatcharr](https://github.com/Dispatcharr/Dispatcharr)** server, an **Xtream Codes** account or an **M3U playlist**, with their program guide. Movies and series of the same sources become one library, and your **Jellyfin** or **Plex** server gets its own tab. In English and French.

[![Release](https://img.shields.io/github/v/release/Sim7b/tele)](../../releases/latest) [![License: GPL v3](https://img.shields.io/badge/license-GPLv3-blue)](LICENSE) ![Android TV 8.0+](https://img.shields.io/badge/Android%20TV-8.0%2B-3ddc84)

| Immersive home | Classic home |
|---|---|
| ![Immersive home](docs/screenshots/immersive.jpg) | ![Classic home](docs/screenshots/home.png) |

## Highlights

- **Fast zapping**: ↑ / ↓ or the channel digits, a channel panel with its guide over the live picture, previews on the home.
- **One clean list of channels**: several sources together, providers' names and categories cleaned by a reference bouquet (France, Belgium, Switzerland, Canada), HD / FHD / 4K versions merged into one channel.
- **Program guide** with reminders, replay (catch-up), recordings and live pause.
- **Movies and series like Plex**: grouped across sources, TMDB artwork and rankings, continue watching, next episode, intro skip.
- **Sport**: the calendars, scores and standings of the teams and competitions you follow, with the channel showing each match.
- **Phone remote**: scan a QR code to control the TV and change all its settings from a phone.
- **Light on small devices**: the memory and buffers sized for the device, an ultra light mode for the smallest boxes.
- **Private**: credentials stay encrypted on the TV, no account, no tracking.

## Features

### Live TV

- Two home styles, chosen at the first launch: **immersive** (the program in focus over the whole screen) or **classic** (8 favorite tiles, categories and a channel grid).
- **Channel preview** on the home and in the guide after a chosen delay (with or without sound); OK opens it full screen without reloading.
- **Favorites**, hidden channels and categories, categories renamed and moved, lists of channels of your own.
- **Several sources at once**, their categories merged or kept apart; a failing Xtream or M3U channel is played from another source.
- **Reference bouquet**: channels recognized whatever the spelling ("FR | TF1 FHD"), with their usual name, number and category; their versions become the streams of one channel.
- **Stream picker** and **quality** setting (best, Full HD max, HD max); a channel that keeps stalling drops to a lower quality for a while.
- **Free provider connections** (Dispatcharr): shown in the header, never taken by a preview.
- **Search** by name, number, program or voice, forgiving typing mistakes ("eurospot").
- **Start screen** of your choice: home, last channel, guide, movies, series or the last screen used.

| Search | Channel number |
|---|---|
| ![Search](docs/screenshots/search.png) | ![Channel number](docs/screenshots/channel-number.jpg) |

### Guide, replay and recordings

- Dispatcharr grid, or **XMLTV** for Xtream / M3U (`.xml`, `.gz`, `.zip`, the playlist's `url-tvg`), read as a stream and kept on the device.
- **Guide grid**: channels in rows, 30 hours in columns, by category; CH+ / CH− by page, digits to a channel.
- **Reminders** on coming programs, **match alerts** for the followed sport.
- **Replay** of the past day (Xtream catch-up, Dispatcharr with the plugin), and the program on air **watched again from its start**.
- **Recordings** of a program on air or planned from the guide.
- **Live pause** that survives a network cut of up to 30 minutes.

### Player

- Media3 / ExoPlayer with hardware decoding, automatic reconnection, clear error messages.
- Info banner (program, resolution, codecs), audio tracks and subtitles, picture format, playback speed.
- **Subtitles** styled to your taste (size, color, background, height), downloaded from OpenSubtitles when a file has none.
- **Buffer** automatic for the device (larger after repeated stalls) or fixed, from small to maximum.
- **VLC as a fallback**: when VLC is installed, a stream the player cannot play opens there (Menu on the error, or by itself); movies and series resume in Télé where VLC stopped.
- Phones and tablets: touch controls, and **Chromecast**.

### Movies and series

- One library from every source, **grouped by TMDB id** (else title and year), whatever the playlist groups; only the titles TMDB recognizes by default.
- Rows: continue watching, new episodes, my list, selections, latest, genres, best rated, TMDB rankings (trending, popular, in theaters), **Because you watched…**.
- Movies and Series tabs filtered by country, studio, genre, decade, **rating**, audio and subtitle languages.
- **Sheets** with the quality, audio and subtitles of each file, the **source chosen** at once (and for each episode), "You may also like", the cast, the trailer.
- A Plex-like player: 10 s / 30 s jumps, **skip intro and credits** (TheIntroDB), next episode countdown, the audio and subtitle languages kept for each series.
- Languages measured or estimated from the groups ("FR | VOSTFR", "MULTI"…); foreign titles dubbed or in their original version with subtitles (setting).
- Search by title or by actor and director (TMDB).
- **Trakt** and **Simkl**: watchlist on the home, watched titles sent to the history.
- Logos and HD backdrops from **TMDB** or **Fanart.tv**, the one you prefer first.
- **Originals** of each streaming service (Apple TV+, Canal+, Netflix…) in its row and on its screen, found from the network or studio TMDB gives (Ted Lasso and Silo under Apple TV+, Le Bureau des légendes under Canal+), even without a TMDB key on the TV.
- **Studios** (Marvel, Pixar, Warner Bros., A24, Studio Ghibli, Gaumont…): a row of logos like the streaming services, each opening the titles of the library it made.
- **Library**: the movies and series of your **Jellyfin** or **Plex** server in a tab of their own (continue watching, latest added, one row per library), never mixed with the other sources; played directly from the server, which is told where you stopped and what you watched.

### Sport

- Follow teams and competitions (football, rugby, F1, MotoGP, NBA, NFL…): a tab per competition with its calendar, live scores, results and standings, and the channel of the guide showing each match.

  ![Sport](docs/screenshots/sport.png)

### Phone remote

- **Settings → System → Phone remote** shows a QR code; the phone that scans it (same network) stays paired until you remove it from the TV.
- Its page shows **what plays** (title, program, progress) with play / pause, jumps, channel up / down, volume, audio and subtitles; a **D-pad**; a **search** that launches a channel or a title; **every setting** except the parental control; the **sources**, added or changed.
- Passwords, keys and M3U links are never sent to the phone.

### Profiles and parental control

- **Profiles** with their own favorites, positions, lists and selections, an optional code, a kids profile; "Who is watching?" at startup.
- **Parental control**: a 4-digit code locks the categories you choose, and the movies and series if you wish.

  ![Profiles](docs/screenshots/profiles.png)

### On the TV and around it

- **Google TV home**: favorite channels in a row of the system home, movies and series in Play Next.
- **Google Assistant**: "Play TF1", "Watch season 2 of …".
- **Resume on another TV** and synced favorites, positions and reminders between the TVs of a Dispatcharr user (Télé API plugin).
- **Copy to another TV**: the whole configuration sent over the local network, encrypted with a code.
- **In-app updates** from the GitHub releases.

### Small devices and slow networks

- **Memory** sized for the device: large heap, caches from the heap available, emptied when Android lacks memory.
- **Ultra light mode** (automatic on devices short of memory): no artwork, previews or background work.
- **Storage and memory** screen: what each cache takes, emptied one by one.
- **DNS**: the system, Cloudflare, Google, Quad9 or your own DNS over HTTPS service, against the blocks of some internet providers.
- **Xtream subscription**: its end date and the connections in use, on the source.

### Appearance

- 6 backgrounds including a light theme, 6 accent colors, 3 interface densities.
- Settings by section: a menu on the left, the section on the right.

  ![Settings](docs/screenshots/settings.png)

## Supported sources

| Source | Input | Guide | Movies and series |
|---|---|---|---|
| Dispatcharr | Server address + API key | Dispatcharr grid | Dispatcharr VOD |
| Xtream Codes | Address, username, password (or a `get.php?username=…` link) | Provider `xmltv.php` | Provider VOD |
| M3U / M3U8 | Playlist link | XMLTV link, else the playlist `url-tvg` | Playlist entries |
| Jellyfin (or Emby) | Server address, user name and password | – | Its movie and series libraries |
| Plex Media Server | Server address, account linked with a code on plex.tv/link | – | Its movie and series libraries |

## Télé API plugin for Dispatcharr

An optional plugin ([`dispatcharr-plugin/`](dispatcharr-plugin/README.md)) makes Télé faster and richer with a Dispatcharr server, for **standard users**: channels and current programs in one call, replay, free connections, sync between TVs, a ready VOD catalog with TMDB matches and measured languages, sport, subtitles, Fanart.tv artwork, and a page for the admins.

Install it from Dispatcharr with the repository `https://github.com/Sim7b/tele/releases/latest/download/manifest.json`, or with `tele_api-<version>.zip` attached to each release. Without it, Télé uses the standard Dispatcharr API.

## Installation

1. Download `tele-vX.Y.Z.apk` from the [latest release](../../releases/latest).
2. Install it on the TV:

   ```bash
   adb connect <tv-ip>:5555
   adb install tele-vX.Y.Z.apk
   ```

3. Open **Settings → Sources → Add a source** (or add it from your phone with the phone remote).

Later versions install from the app itself (**Settings → System**). Each pull request also builds a debug APK in the artifacts of its "Build APK" run.

## Remote control

| Screen | Key | Action |
|---|---|---|
| Home | OK / long press | Watch / favorites, hiding, moving, stream |
| Player | ↑ ↓, CH+ CH− | Previous / next channel |
| Player | ← | Channel panel with the guide |
| Player | OK, Info | Info banner (long press: stream picker) |
| Player | → or Menu | Playback options (on an error: open in VLC) |
| Guide grid | Arrows / Back | Programs and channels / back to now, then close |
| Movies and series | ← / → | 10 s back / 30 s forward |
| Anywhere | Back | Close, then go back |

## Privacy and security

- Sources, keys and passwords stay **on the device**, encrypted with a key of the Android Keystore; the app has no server and no default credentials.
- The Dispatcharr API key is only sent to the Dispatcharr server, never to the providers or to VLC.
- The phone remote only answers phones paired by the QR code, on the local network; it never sends a secret back.
- Third-party services, only when you use them: TMDB, TVmaze, Fanart.tv, Trakt, Simkl, OpenSubtitles and TheIntroDB (with your keys or the plugin's; only titles and ids are sent), sport data through the plugin, your DNS over HTTPS service if chosen, and the public GitHub API for updates.

## Build from source

Requirements: [mise](https://mise.jdx.dev) (installs the JDK and the tooling from `mise.toml`), the Android SDK, and an **Android TV 8.0+** device (API 26).

```bash
git clone https://github.com/Sim7b/tele.git
cd tele
mise install
./gradlew assembleDebug
```

Install on a TV with network debugging:

```bash
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> The debug build is much slower than the release build (on NVIDIA SHIELD: cold start in 4.0 s versus 0.6 s). For daily use, build a signed release:
>
> 1. create a key: `keytool -genkeypair -keystore release.jks -alias tele -keyalg RSA -keysize 4096 -validity 10000`;
> 2. create `keystore.properties` at the project root:
>    ```properties
>    storeFile=release.jks
>    storePassword=…
>    keyAlias=tele
>    keyPassword=…
>    ```
> 3. run `./gradlew assembleRelease`, then get `app/build/outputs/apk/release/app-release.apk`.
>
> `*.jks`, `*.keystore` and `keystore.properties` are excluded from the repository.

## Architecture

```
app/src/main/java/io/github/sim7b/tele/
├── MainActivity.kt          Single activity, navigation, welcome screen
├── MainViewModel.kt         Loads channels and guide for the active source
├── data/
│   ├── model/               Channel, program, source (SourceConfig)
│   ├── remote/              Dispatcharr, Xtream, M3U and XMLTV guide clients, shared HTTP client
│   ├── parser/              Streaming readers of M3U playlists and XMLTV guides
│   ├── epg/                 Current / next program, local times
│   ├── storage/             Persistent settings (SharedPreferences)
│   └── UiText.kt            User-facing messages from the data layer, resolved in the UI locale
├── playback/                Media3 player (OkHttp, retries, technical info)
└── ui/                      Jetpack Compose for TV screens and components
```

Technical choices:

- **A single OkHttp client** shared by the API and the player: TLS connections are reused from one channel switch to the next.
- **The Dispatcharr API key** is only sent to the Dispatcharr server, never to the provider it redirects to.
- **Playlists and guides read as streams**: playlists of tens of thousands of entries and guides of tens of MB are never fully loaded in memory. Only useful programs (−3 h / +30 h) of known channels are kept.
- **Local cache** of channels and current programs, for a home screen shown without waiting for the network.
- **Performance logs**: `adb logcat -s TVPerf` (loading, first frame on channel switch).

## Development

- Tooling is pinned in `mise.toml` (JDK, Node for semantic-release, [prek](https://github.com/j178/prek)), with a 7-day minimum release age.
- Install the git hooks once: `prek install --install-hooks` (YAML, GitHub Actions security with zizmor, conventional commit messages).
- Tests and lint: `./gradlew testDebugUnitTest lintDebug`.
- README screenshots, drawn on the JVM with demo data: `./gradlew testDebugUnitTest --tests '*ReadmeScreenshots*' -Ptele.screenshots=docs/screenshots` (also the **Screenshots** workflow).
- Startup profile (Baseline Profile): generated on an emulator by the **Baseline profile** workflow, which opens a pull request with `app/src/main/generated/baselineProfiles`.
- Commits follow [Conventional Commits](https://www.conventionalcommits.org): on each push to `main`, [semantic-release](https://semantic-release.gitbook.io) computes the version (`feat`, `fix` and `perf` bump the patch number, breaking changes the minor one), updates `CHANGELOG.md` and `gradle.properties`, builds the signed APK and publishes the GitHub release.
