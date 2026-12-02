# Security & Privacy Policy

## Core Guarantees

- **Zero credentials in source:** No signing keystores, passwords, cookies, OAuth tokens, API keys, personal filesystem paths, or private LAN IP addresses exist in this repository. `build.ps1` passes signing secrets strictly via `apksigner` `env:` variables (`KEYSTORE_PASS`, `KEY_PASS`), never CLI `pass:` arguments. Every push and Pull Request is scanned by `scripts/check-maintenance.py --offline`.
- **No reading of third-party apps' private data:** Media discovery uses only public Android interfaces (`Media3` `MediaSessionService`, `MediaBrowserService`, `SystemMediaSessions` when `NotificationListenerService` is granted, standard public music broadcasts, or the user-authorized `MediaSession` shell bridge). It never reads another app's private storage, databases, cookies, or login tokens.
- **Zero microphone permission:** Both the 60fps visualizer (`MusicVisualizerView`) and stage visual effects (`MusicStageEffectView`) are deterministic VSync animations and do not declare or request `RECORD_AUDIO`.
- **No bulk offline lyric scraping:** Prefetch warms only the single currently playing track in transient RAM (`LiveLyrics.CACHE`) after a 2-second debounce while Home is focused, writes zero lyrics to disk, and clears under memory pressure (`MemoryTrimmer`).

## Subsystem Security Controls

### 1. Local ADB Loopback Auto-Bridge (`LocalBridgeAutoStart`, `SpotifyMediaBridge`)
- Connects **strictly to IPv4 loopback (`127.0.0.1:5555`)**—never to any remote host.
- Generates and stores its RSA-2048 keypair exclusively inside `Context.getFilesDir()` (app-private storage, explicitly excluded from backups).
- Always requires explicit user consent through Android's standard `"Allow USB debugging?"` dialog before starting `SpotifyMediaBridge` from the launcher's own `base.apk`.
- Asynchronous artwork URI fetching (`SpotifyMediaBridge.extractArtUri`) allows only `https://` and `content://`, rejects private/loopback/link-local DNS targets (SSRF guard), caps redirects at `2` safe HTTPS hops, and bounds payload size at `2 MB` (4-entry LRU).

### 2. Ephemeral Wi-Fi QR LAN Companion (`LanCompanionServer`, `LanCompanionProtocol`)
- Binds an ephemeral port (`ServerSocket(0)`) **only while `LanTransferDialog` is open** and closes immediately when the dialog dismisses or the Activity stops.
- Rejects any remote peer whose IPv4 address is outside RFC1918 LAN ranges (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`).
- Protects every endpoint (`GET /<token>/`, `GET /<token>/backup.json`, `POST /<token>/upload`) with a per-session **64-bit `SecureRandom` token** verified using constant-time byte comparison.
- Enforces a bounded 3-worker pool, magic-byte file verification, strict size limits (`JPG`/`PNG`/`WEBP` ≤ `35 MB`, `MP4` ≤ `200 MB`, `.ttf`/`.otf` ≤ `20 MB`, JSON backup ≤ `1 MB`), and 64 KB chunked disk streaming.

### 3. Configuration Backup & Restore (`LauncherBackupPolicy`, `LauncherBackupManager`)
- Export and import are restricted to **10 explicitly allowlisted non-secret `SharedPreferences` stores** plus validated `app_folders.json` and `order.txt` (`tvhome-order 1` header, ≤ `256 KB`).
- Explicitly blocks secret stores (`lyrics_access`, `local_bridge_auto`, `spotify_access`) and strips any preference key containing `token`, `cookie`, `secret`, `private`, `sp_dc`, `password`, `auth`, or `rsa_` (case-insensitive) on both export and tampered import.

### 4. Lyrics Network & Parser Boundaries (`LiveLyrics`, `ExtraLyricSources`, `ProviderLyrics`)
- Lyric HTTP GET requests enforce HTTPS and an explicit domain allowlist (`LiveLyrics.allowedHost`: `lrclib.net`, `api.betterlyrics.org`, `lyrics-api.boidu.dev`, `unison.betterlyrics.org`, `lrc.red`, `lyrics-storage.binimum.org`, `lyricsplus.prjktla.my.id`, `lyrics.kugou.com`, `link.binimum.org`, `spclient.wg.spotify.com`).
- Keyless YouTube Music Lyrics tab fallback posts strictly to `music.youtube.com/youtubei/v1/{next,browse}` and runs only when a validated 11-character `youtubeId` is present.
- TTML/QRC XML parsers reject `DOCTYPE`, external entities (XXE), and oversized payloads before parsing.

### 5. Background RAM Cleaner (`RamCleaner`, `RamCleanerPolicy`)
- Uses standard Android `KILL_BACKGROUND_PROCESSES` only on explicit user click from Control Center or `DeviceInfoDialog`.
- Never stops the launcher, the active playing/paused music app, the active IME, or core Android TV / Google TV / Xiaomi TV system packages (`com.android.*`, `com.google.android.tv*`, `com.google.android.leanback*`, `com.google.android.gms`, etc.).

### 6. Supply Chain & Native Binary Safety
- Third-party Maven jars (`kuromoji-core-0.9.0.jar`, `kuromoji-ipadic-0.9.0.jar`, `snakeyaml-2.7.jar`) are pinned by SHA-256 in [`libs/checksums.json`](libs/checksums.json) and verified by `scripts/fetch-libs.ps1`, `package-reading.py`, and CI.
- `native/` uses zero external Rust crates, compiles `pixels_jni.c` with `-Wall -Wextra -Werror`, enforces 16 KB ELF page alignment, and verifies `NEEDED` dynamic libraries via `llvm-readelf` on every build.

## Before Publishing or Forking

- Keep your signing `.keystore` / `.jks` file and `.env` outside this repository (both are blocked by [`.gitignore`](.gitignore)).
- Run `python scripts/check-maintenance.py --offline` before committing or pushing.
- Do not commit decompiled third-party base APKs (`work/` or `*.apk`) unless you hold distribution rights for them.
