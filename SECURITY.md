# Security & Privacy Policy

## Core Guarantees

- **Zero credentials in source:** No signing keystores, passwords, cookies, OAuth tokens, API keys, personal filesystem paths, or private LAN IP addresses exist in this repository. `build.ps1` passes signing secrets strictly via `apksigner` `env:` variables (`KEYSTORE_PASS`, `KEY_PASS`), never CLI `pass:` arguments. Every push and Pull Request is scanned by `scripts/check-maintenance.py --offline`.
- **Zero-ADB media discovery & no private data reads:** Media discovery uses only public Android interfaces (`Media3` `MediaSessionService`, `MediaBrowserService`, `SystemMediaSessions`, and standard public music broadcasts). It never ships an ADB shell bridge and never reads another app's private storage, databases, cookies, or login tokens.
- **Zero microphone permission:** Both the 60fps visualizer (`MusicVisualizerView`) and stage visual effects (`MusicStageEffectView`) are deterministic VSync animations and do not declare or request `RECORD_AUDIO`.
- **No bulk offline lyric scraping:** Prefetch warms only the single currently playing track in transient RAM (`LiveLyrics.CACHE`) after a 2-second debounce while Home is focused, writes zero lyrics to disk, and clears under memory pressure (`MemoryTrimmer`).

## Subsystem Security Controls

### 1. Zero-ADB Media & IPC Boundaries (`Media3SessionClient`, `PublicMusicBroadcasts`, `SystemMediaSessions`)
- Binds `Media3` / `MediaBrowserService` strictly with `bindFlags == 0` (never cold-starting closed apps).
- Validates `Binder.getCallingUid()` against the bound service UID and enforces a `512 KB` incoming `Parcel` limit in `Media3SessionClient`.
- Restricts `PublicMusicBroadcasts` to genuine music player packages; `SystemMediaSessions` registers `GuardRevival` idempotently without spawning background processes or polling storms on low-RAM TVs.

### 2. Intent, File Import & Owned-Delete Guards (`IntentSecurity`, `WallpaperMedia`, `WallpaperCollectionHelper`)
- `IntentSecurity` validates `market://launch` URIs and blocks non-exported or privileged permission-gated targets (Confused Deputy defense).
- `WallpaperMedia.copy(Context, Uri)` supports `content://` and external `file://` imports while blocking `/data/data/`, `/data/user/`, `/data/user_de/`, `/data/system/`, `/data/misc/`, `/proc/`, `/sys/`, `/dev/`, and `getDataDir()`, and verifies `OsConstants.S_ISREG(Os.fstat(fd))` + `Os.readlink("/proc/self/fd/" + fd)` on the opened `ParcelFileDescriptor` against symlink and TOCTOU escapes.
- Long-press deletion (`WallpaperMedia.isOwnedWallpaperPath`, `WallpaperCollectionHelper.canDeleteEntry`) is strictly confined to direct children of the launcher's own `files/wallpapers/` directory and legacy `files/live-wallpaper.mp4`, protecting external `/sdcard/Pictures`, `/sdcard/Download`, and USB originals.

### 3. Ephemeral Wi-Fi QR LAN Companion (`LanCompanionServer`, `LanCompanionProtocol`)
- Binds an ephemeral port (`ServerSocket(0)`) directly on the active LAN IPv4 address **only while `LanTransferDialog` is open** and closes immediately when the dialog dismisses or the Activity stops.
- Rejects any remote peer outside RFC1918 LAN ranges (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), validates the `Host` header against DNS rebinding, blocks cross-origin browser CSRF (`Origin` / `Sec-Fetch-Site`), and verifies a per-session **64-bit `SecureRandom` token** in constant time.
- Enforces a bounded 3-worker pool, magic-byte file verification, strict size limits (`JPG`/`PNG`/`WEBP` ≤ `35 MB`, `MP4` ≤ `200 MB`, `.ttf`/`.otf` ≤ `20 MB`, JSON backup ≤ `1 MB`), and 64 KB chunked disk streaming.

### 4. Configuration Backup & Restore (`LauncherBackupPolicy`, `LauncherBackupManager`)
- Export and import are restricted to explicitly allowlisted non-secret `SharedPreferences` stores plus validated `app_folders.json` and `order.txt` (`tvhome-order 1` header, ≤ `256 KB`).
- Explicitly blocks secret stores, strips any preference key containing `token`, `cookie`, `secret`, `private`, `sp_dc`, `password`, `auth`, or `rsa_` (case-insensitive), and rejects sandbox paths on import.

### 5. Lyrics Network & Parser Boundaries (`LiveLyrics`, `ExtraLyricSources`, `ProviderLyrics`)
- Lyric HTTP GET requests enforce HTTPS and an explicit 6-host allowlist (`LiveLyrics.allowedHost`: `lrclib.net`, `lyrics-api.boidu.dev`, `unison.betterlyrics.org`, `lrc.red`, `lyrics-storage.binimum.org`, `lyrics.kugou.com`).
- Keyless YouTube Music Lyrics tab fallback posts strictly to `music.youtube.com/youtubei/v1/{next,browse}` and runs only when a validated 11-character `youtubeId` is present.
- TTML/QRC XML parsers reject `DOCTYPE`, external entities (XXE), and oversized payloads before parsing.

### 6. Background RAM Cleaner (`RamCleaner`, `RamCleanerPolicy`)
- Uses standard Android `KILL_BACKGROUND_PROCESSES` only on explicit user click from Control Center or `DeviceInfoDialog`.
- Never stops the launcher, the active playing/paused music app, the active IME, or core Android TV / Google TV / Xiaomi TV system packages.

### 7. Supply Chain & Native Binary Hardening
- `snakeyaml-2.7.jar` is pinned by SHA-256 in [`libs/checksums.json`](libs/checksums.json) and verified by `scripts/fetch-libs.ps1`, `package-reading.py`, and CI.
- `native/` uses zero external Rust crates, compiles `pixels_jni.c` with `-Wall -Wextra -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 -fvisibility=hidden`, links with `-Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -Wl,-z,relro,-z,now,-z,noexecstack`, and audits JNI exports and `NEEDED` dynamic libraries via `llvm-readelf` on every build.

## Before Publishing or Forking

- Keep your signing `.keystore` / `.jks` file and `.env` outside this repository (both are blocked by [`.gitignore`](.gitignore)).
- Run `python scripts/check-maintenance.py --offline` before committing or pushing.
- Do not commit decompiled third-party base APKs (`work/` or `*.apk`) unless you hold distribution rights for them.
