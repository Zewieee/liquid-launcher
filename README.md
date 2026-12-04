<div align="center">

# Liquid Launcher

**A frameless Clear Glass UI, zero-dependency Rust/JNI graphics engine, LAN QR transfer/backup hub, and 60fps live-lyrics music stage for Android TV.**

[![CI Build & Security Audit](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml)
[![Lyric Providers Health](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml)
[![Version](https://img.shields.io/badge/release-v3.3--fix.161-0ea5e9?style=flat-square)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Download APK](https://img.shields.io/badge/Download-APK_(Android_TV)-2563eb?style=flat-square&logo=android&logoColor=white)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Android API](https://img.shields.io/badge/Android_TV-API_26%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#prerequisites)
[![Rust](https://img.shields.io/badge/Rust-1.85.1_(JNI)-f97316?style=flat-square&logo=rust&logoColor=white)](#architecture)
[![Page Size](https://img.shields.io/badge/ELF_Alignment-16_KB-6366f1?style=flat-square)](#key-features)
[![License: MIT](https://img.shields.io/badge/License-MIT-22c55e?style=flat-square)](LICENSE)
[![Security](https://img.shields.io/badge/Security-Policy-10b981?style=flat-square)](SECURITY.md)

**English** · [Tiếng Việt](README_VI.md)

[Screenshots](#screenshots) · [Features](#key-features) · [Architecture](#architecture) · [Performance](#performance--memory-engineering) · [Quick Start](#quick-start) · [Testing & CI](#testing--on-device-verification) · [Security](#security--privacy-by-design)

</div>

---

## Overview

**Liquid Launcher** is an Android TV launcher overlay engineered for **frameless translucent Clear Glass**, **remote D-pad ergonomics**, **low-RAM living-room hardware (1.5–2 GB TVs)**, and **60fps fluidity**. It combines **104 Java overlay modules**, a **zero-dependency Rust + C JNI engine (`4` native source files)**, a **bundled + standalone public `MediaSession` ADB bridge**, **28 host API stubs**, and **50 verification classes** (**4** pure-JVM host suites + **43** default on-device ART suites + **2** opt-in live suites; **8,496/8,496** assertions passing on TV as of `v3.3-fix.161`).

> **Download & Repository Scope:** Ready-to-install signed APKs (with verified `SHA256SUMS.txt`) are published exclusively under **[GitHub Releases](https://github.com/Zewieee/liquid-launcher/releases/latest)**. This Git repository itself remains **100% source-only** (`src/`, `native/`, `bridge/`, `stubs/`, `stubs-extra/`, `validation/`, and build/maintenance tooling)—never committing `.apk`/`.jar` binaries, decompiled `work/` assets, signing keystores, or local `.env` files. See [SECURITY.md](SECURITY.md) and [Quick Start](#quick-start).

---

## Screenshots

<div align="center">

### Frameless Clear Glass Home & Top Dock (`MODE_DOCK` 4-Capsule Visualizer)
![Liquid Launcher Home & Top Dock](docs/screenshots/home.jpg)

### 60fps Music Stage Popup & Synced Japanese Lyrics (`MODE_STAGE` 28-Capsule Visualizer)
![Liquid Launcher Music Stage Popup](docs/screenshots/music-stage.jpg)
*Note: Captured on an earlier v3.3 build; `v3.3-fix.157`–`fix.161` further simplified the stage to a borderless full-height lyrics column (with zero status placeholder text), single bottom control row, 3 stage modes (`Glass` / `Vinyl` / `Drift`), zero-darkening 1:1 artwork blur, and adaptive dark ink on bright/white covers.*

### Clear Glass Control Center (Native Rust Blurred Backdrop)
![Liquid Launcher Control Center](docs/screenshots/control-center.jpg)

</div>

---

## Key Features

### 1. Frameless Clear Glass Home, Control Center & Native Rust/JNI Engine
- **Unified Clear Glass Material (`GlassPolicy`, `SingleMode`, `AppFocusGlass`, `DockGlass`, `HomeDepthMotion`):** Frameless frosted Clear Glass across Home, Top Dock, Clock, Folders, Dialogs, and Control Center, with automatic wallpaper palette tinting (`WallpaperTheme`, `WallpaperIcons`) and transparent/no-band option. The legacy refractive lens buffer path was retired in `fix.150` (`0 MB` lens allocations).
- **Zero-Dependency Rust/JNI Graphics (`native/`):**
  - Fast native blur with explicit scratch-buffer trimming (`lib.rs`, `RustBlur`).
  - Native icon material recoloring (`pixels.rs`, `RustPixels`).
  - Native GLESv2 video wallpaper frame rendering (`video.rs`, `RustVideo`).
  - Strict `-Wall -Wextra -Werror` C JNI shim (`pixels_jni.c`), built for `armeabi-v7a` and `arm64-v8a` with **16 KB ELF page alignment** (`-Wl,-z,max-page-size=16384`) and an audited `NEEDED` allowlist (`libc.so`, `libdl.so`, `libm.so`, `liblog.so`, `libjnigraphics.so`, `libGLESv2.so`).
- **Home Organization & Telemetry:**
  - **App Folders** (`FolderUi`, `FolderStore`, `FolderOrder`, `FolderTiles`) with off-thread persistence, **Recent Apps** (`RecentApps`), and quick **Uninstall** (`UninstallAction`).
  - **Off-Thread App Search** (`AppSearch`, `SearchMatcher`) and live **Top Dock CPU/RAM Telemetry** (`DockStats`, 3s CPU / 5s RAM idle-expiring worker).
  - **Custom Fonts** (`FontChoice`, `FontImport`): 5 built-in families (`Default`, `Sans`, `Serif`, `Mono`, `Condensed`) plus imported `.ttf`/`.otf` fonts applied without per-frame view scans.
- **3-Column Control Center & Device Info (`ReferenceControlPanel`, `ControlPanelHelper`, `AdjustmentMode`, `DeviceInfoDialog`, `DeviceInfoReader`, `AvatarStore`):**
  - Network shortcut, live **Device Info** dialog (CPU, RAM, storage, uptime, active palette, one-click RAM clean), live Wallpaper preview tile, Clock/Date with custom user Avatar, interactive D-pad **Backlight / Volume / Picture** rings, plus Dock, TV Inputs, Free RAM, TV Settings, and Home controls.
- **Wallpaper Gallery, GLESv2 Video Wallpapers & Rotation (`WallpaperGallery`, `WallpaperRenderer`, `WallpaperVideo`, `WallpaperThumbLoader`, `LiveWallpaper`):**
  - Supports static images and hardware-decoded MP4 video wallpapers via GLESv2 with automatic `90°`/`270°` MP4 rotation aspect handling, bounded parallel thumbnail decoding (`MAX_IN_FLIGHT = 2..3`), and smooth dock transitions.
- **Multi-Pack UI Sound Engine & Idle Ambient Clock (`CrystalSoundEngine`):**
  - **6 procedural 44.1 kHz 16-bit PCM acoustic packs** (`PS5 Cosmic Glass`, `Apple tvOS Velvet`, `Switch Joy-Con Pop`, `Zen Water Droplet`, `Cyber Hologram`, `Hi-Fi Mech & Kalimba`) + **Steam Big Picture** WAV pack + **Off**, synthesized once off-thread into cache.
  - Optional **Ambient Idle Clock HUD** (default `180 s` idle timeout) with clean activity teardown.

### 2. Wi-Fi QR Phone Transfer, Typed JSON Backup & Smart RAM Cleaner
- **Wi-Fi QR Phone Transfer Hub (`QrMatrixEncoder`, `LanCompanionProtocol`, `LanCompanionServer`, `LanTransferDialog`):**
  - Built-in zero-library **ISO/IEC 18004 QR encoder** (Versions 1–6, Byte mode, ECC-L GF(256) Reed-Solomon, best-mask selection) accessible directly from Settings (`SettingsIconPanel`).
  - Opens an ephemeral **LAN-only HTTP/1.1 server** strictly while the dialog is on screen (`ServerSocket(0)`), enforcing RFC1918 client filtering, a **64-bit random per-session URL token** verified in constant time, a bounded 3-worker pool, magic-byte file sniffing, and **64 KB direct-to-disk streaming** (zero full-file RAM buffering).
  - Send wallpapers (`JPG`/`PNG`/`WEBP` ≤ `35 MB`, `MP4` ≤ `200 MB`), custom fonts (`.ttf`/`.otf` ≤ `20 MB`), or export/import JSON backups (`≤ 1 MB`) directly from any phone browser on the same Wi-Fi—no cloud, no account, no companion app.
- **Typed JSON Backup & Restore (`LauncherBackupManager`, `LauncherBackupPolicy`):**
  - Exports and restores **10 allowlisted `SharedPreferences` stores** (`launcher_settings`, `launcher_font`, `crystal_ui_sound`, `wallpaper_icon_theme`, `wallpaper_collections`, `wallpaper_rotation`, `live_wallpaper`, `liquid_music_stage`, `liquid_lyric_choices`, `liquid_lyric_offsets`) with full Android type fidelity (`boolean`, `int`, `long`, `float`, `String`, `StringSet`), plus `app_folders.json` and `order.txt` (`tvhome-order 1` validated).
  - Explicitly blocks secret stores (`lyrics_access`, `local_bridge_auto`, `spotify_access`) and any key containing `token`, `cookie`, `secret`, `private`, `sp_dc`, `password`, `auth`, or `rsa_` on both export and import, and safely falls back when referenced local font/video files do not exist on another TV.
- **Smart Music-Safe RAM Cleaner (`RamCleaner`, `RamCleanerPolicy`):**
  - Available in Control Center (`Free RAM`) and `DeviceInfoDialog` using standard `KILL_BACKGROUND_PROCESSES` + `MemoryTrimmer` cache release.
  - Explicitly protects the **active playing/paused music app** (detected via Dock and MediaSession bridge), the launcher itself, the active IME, and core Android TV / Google TV / Xiaomi TV services, then reports freed MB, free RAM %, closed background app count, and the preserved music app name.

### 3. 4-Tier Media Discovery & Self-Healing Local ADB Auto-Bridge
1. **Bundled Public `MediaSession` Shell Bridge (`SpotifyMediaBridge`, `SpotifyBridgeProvider`, `LocalBridgeAutoStart`):**
   - Packaged directly inside `classes2.dex` (and buildable standalone under `bridge/`) so `app_process` always executes the exact version-matched helper reading public `MediaSession` metadata and `ALBUM_ART_URI`/`ART_URI`/`DISPLAY_ICON_URI` (via a bounded ≤ `2 MB` HTTPS/`content://` SSRF-safe cover fetcher with 4-entry LRU).
   - Pure-Java ADB v1 loopback client (`127.0.0.1:5555` only, local RSA-2048 keypair in `filesDir`) triggered once by user consent via the conditional `"Enable bridge"` / `"Auto on boot"` pill through Android's standard `"Allow USB debugging?"` dialog. Detaches cleanly via `trap '' HUP` + `setsid` (immune to PTY `SIGHUP`), verifies `"Always allow"` persistence (`probeAlwaysAllow()`), wakes Dock & Music Stage in `0 ms`, and automatically restarts after TV reboots with zero PC required.
2. **Direct System `MediaSessionManager` (`SystemMediaSessions`):** Reads active system `MediaSession`s inside the launcher when `NotificationListenerService` access is available on non-low-RAM TVs.
3. **Zero-Cold-Start `Media3` & `MediaBrowserService` (`SpotifyMetadata.DirectHub`, `Media3SessionClient`, `GenericMediaBrowser`, `MochyMediaBrowser`):**
   - Short-circuits when the shell bridge is healthy (`needsDirectFallback`), and probes without `BIND_AUTO_CREATE` (`bindFlags == 0`) so closed apps are never cold-started in the background.
   - Connects directly to running AndroidX `MediaSessionService`/`MediaLibraryService` apps (e.g. BitChord TV 1.10.1+, Metrolist, InnerTune, OuterTune, RiMusic) and legacy `MediaBrowserService` players, sharing ref-counted connections with a `750 ms` Dock ↔ Popup grace handoff.
4. **Dynamic Public Music Broadcasts (`PublicMusicBroadcasts`):** Zero-permission dynamic `BroadcastReceiver` (active only with `DirectHub`) supporting standard public Spotify/MIUI/Android/HTC/Last.fm broadcasts with `AudioManager.dispatchMediaKeyEvent` controls.

### 4. Borderless 60fps Music Stage, 3 Visual Modes & Zero-Darkening Blur
- **Zero-Darkening Crisp 1:1 Artwork Blur (`MusicBackdropView`):**
  - Renders a `240×135` light-blur atmosphere (`radius=8, passes=2` for Glass/Drift; `14/2 + 7/2` for Vinyl) with **`ATMO_ZERO_DARKENING = true`**—preserving 100% of blurred album RGB brightness with zero HSV value capping, zero luma compression, and zero dark right/bottom scrims.
  - Uses `COVER_FADE_START_FRAC = 0.62f` with a pure C2 quintic smootherstep curve so the left `38.1%` of the stage displays untouched sharp album art before smoothly dissolving into the lyrics column.
- **3 Zero-Permission Visual Stage Modes (`MusicStageEngine`, `MusicStageEffectView`):**
  - **Glass:** Clean cover-to-blur dissolve (`0` overlay draw cost).
  - **Vinyl:** Full blurred atmosphere + spinning turntable record with album center label and pivoting tonearm (settles to `0%` idle CPU when paused).
  - **Drift:** Cover dissolve + breathing glass halo rings and 36 floating bokeh motes that clear the lyrics corridor.
- **Adaptive Dark Ink on Bright/White Covers (`MusicBackdropView`, `MiniPlayer`, `RubyLyricsView`, `MusicVisualizerView`):** Independently measures Rec.709 perceived luminance (`LIGHT_BG_LUMA_THRESHOLD = 168f`) for the bottom-left HUD and right lyrics column (with instant `0 ms` region estimation + exact post-compose pixel verification). On bright or white covers, lyrics, Romaji, karaoke word-sweep shaders, title/artist, timeline, transport glyphs, pills, focus washes, and the 28-capsule visualizer automatically switch to crisp deep black (`#0E1014`) with a subtle light halo.
- **Clean Single-Row Controls & Zero Placeholder Clutter (`MiniPlayer`, `RubyLyricsView`):** One horizontal D-pad action row (`Previous · Play/Pause · Next · Source ▾ · ✦ Style · ↗ Open app`), a clean top area over the artwork (with the conditional bridge pill auto-hiding `View.GONE` once persistently authorized), and a full-height borderless lyrics column (`bottomClear = 12dp`) that draws zero `"Finding lyrics…"` / `"Lyrics unavailable"` status text when no lyrics are present.
- **60fps Zero-Permission Visualizer (`MusicVisualizerView`):** `MODE_DOCK` (4 backlit translucent capsules) and `MODE_STAGE` (dual-layer silk aura ribbon + 28 symmetric floating glass capsules tinted to album art). Requires **zero `RECORD_AUDIO` permission** and auto-pauses when playback stops or the view leaves screen.

### 5. 7-Source Adaptive Parallel Lyrics, Honest Karaoke & Japanese Romaji
- **2-Wave Adaptive Parallel Lookup (`LiveLyrics`, `ExtraLyricSources`, `LyricSources`, `AggregateLyrics`, `ProviderLyrics`, `AppLiveLyrics`):**
  - **Wave 1 (concurrent keyless primaries):**
    1. **LRCLIB** (`lrclib.net` — `/api/get` + `/api/search`)
    2. **Better Lyrics TTML** (`lyrics-api.boidu.dev` → `api.betterlyrics.org`)
    3. **LrcRed / BiniLyrics TTML** (`lrc.red` cached ISRC → `/api/v1` → `/search.json` + `lyrics-storage.binimum.org`)
    4. **Unison** (`unison.betterlyrics.org`, with 15-minute cooldown after 2 consecutive 404s)
    5. **LyricsPlus** (`lyricsplus.prjktla.my.id`, syllable-timed JSON; never stalls Wave 2)
  - **Wave 2 (adaptive fallback when fast primaries miss or after `1.4 s` without synced lyrics):**
    6. **KuGou Direct** (`lyrics.kugou.com` search + download)
    7. **YouTube Music Lyrics tab** (`music.youtube.com/youtubei/v1/next` + `browse`, keyless, strictly keyed on validated `youtubeId`), plus LRCLIB Romaji title fallback for kana tracks.
  - **App Live Lyrics (`AppLiveLyrics`):** Consumes live `DISPLAY_SUBTITLE` lines from compatible TV music apps (such as BitChord TV) with smooth cascade motion.
- **4-Tier Matching & Quality Scoring (`LyricMatch`, `Lyrics`):** Extracts Japanese corner-quote titles (`「...」`, `『...』`), strips MV/channel noise, deduplicates bilingual separators, rejects TV-size cuts (`isTruncatedForDuration`), and applies conditional `±10 s` duration tolerance for music videos.
- **Honest Karaoke & Underneath Offline Japanese Romaji (`RubyLyricsView`, `JapaneseRomaji`):**
  - Sweeps word/syllable karaoke **strictly when real per-word/segment timestamps exist**—never fabricating timing on plain lyrics.
  - Offline **Kuromoji IPADIC** (SHA-256 verified) places per-word Romaji cleanly **underneath** each Japanese word, paired with tight dark text drop-shadows (`setShadowLayer`) so white lyrics stay legible over bright, zero-darkening backdrops.

---

## Architecture

```mermaid
flowchart LR
    subgraph TV["Android TV Home Overlay (Java · 104 modules)"]
        UI["Clear Glass Home, Dock & Control Center\n(AppFocusGlass · Folders · AppSearch · DockStats · RamCleaner)"]
        LAN["Wi-Fi QR & Backup Hub\n(QrMatrixEncoder · LanCompanionServer · LauncherBackupManager)"]
        STAGE["Music Stage Popup\n(MiniPlayer · MusicBackdropView · MusicStageEffectView · RubyLyricsView)"]
        HUB["4-Tier Media & Lyrics Orchestrator\n(DirectHub · LocalBridgeAutoStart · LiveLyrics · MemoryTrimmer)"]
        KURO["Offline Kuromoji IPADIC\n(JapaneseRomaji · SHA-256 pinned)"]
    end

    subgraph NATIVE["Rust + C JNI Engine (libliquid_blur.so · 16 KB ELF)"]
        BLUR["Blur & Buffer Trim (lib.rs)"]
        PIX["Icon Recolour (pixels.rs)"]
        VID["GLESv2 Video Wallpaper (video.rs)"]
    end

    subgraph INPUTS["Platform, LAN & Public APIs"]
        MEDIA["Public Media APIs\n(Media3 · MediaBrowserService · SystemMediaSessions · Broadcasts)"]
        ADB["Loopback ADB Auto-Bridge\n(127.0.0.1:5555 · Bundled SpotifyMediaBridge)"]
        LYR["7 Keyless HTTPS Lyric Sources\n(Adaptive 2-Wave · Strict Host Allowlist)"]
        PHONE["LAN Phone Browser\n(Ephemeral RFC1918 + 64-bit Token)"]
    end

    MEDIA --> HUB
    ADB -. user-authorized .-> HUB
    LYR --> HUB
    PHONE <--> LAN
    KURO --> STAGE
    HUB --> UI
    HUB --> STAGE
    UI --> NATIVE
    STAGE --> NATIVE
```

---

## Performance & Memory Engineering

Built for 1.5–2 GB Android TV hardware where background memory spikes trigger launcher kills:

| Area | Implementation | Benefit |
| :--- | :--- | :--- |
| **Zero-Rebind Media & O(1) Poll** | `SpotifyMetadata.DirectHub` (`750 ms` grace), bridge-healthy short-circuit, zero-cold-start `bindFlags == 0`, and 4-slot `RevisionSlot` bitmap cache (`Bitmap.getGenerationId()`) | Zero background cold-start thrashing, zero `MediaBrowser` rebind jitter, and `0` steady-state `getPixel`/`SHA-256` JNI churn |
| **60fps Lyrics & Stage Rendering** | Cached `FontChoice.faceEpoch()`, `Cell.blank`, codepoint `cpMetrics`, memoized `LineBlock` (`RubyLyricsView`), and zero-darkening `240×135` worker-reused blur (`MusicBackdropView`) | Zero per-frame allocations and zero `Paint.measureText` JNI calls during karaoke sweep; `Vinyl` settles to `0%` idle CPU on pause |
| **Bounded Worker Pools** | Shared `ThreadPoolExecutor` pools with `allowCoreThreadTimeOut(true)` across lyrics, thumbnails (`MAX_IN_FLIGHT = 2..3`), dock stats, folders, sound synthesis, and LAN companion (3 workers) | Zero per-popup thread spawn churn; idle threads expire automatically |
| **Pre-Popup & Unified Memory Trim** | `MemoryTrimmer.trimBeforePopup` + `MemoryTrimmer.trim` (`ImageCache`, `ControlPanelHelper`, `WallpaperThumbLoader`, `CrystalSoundEngine`, `AvatarStore`, `JapaneseRomaji`, `FastPixelOps`/`lp_trim`, `PopupOptimizer`, `MusicBackdropView`, `WallpaperTheme`, `LiveLyrics`, `SpotifyMetadata`, `heroArtCache`, unlocked Skia scratch flush) | Sheds idle Java + C/Rust buffers before opening `MiniPlayer` (`ARTWORK_DECODE_CAP = 768`) and on `onTrimMemory`; `0 MB` retired lens overhead |
| **Streaming LAN Transfers** | `LanCompanionServer` 64 KB chunked disk streaming | Uploads up to `200 MB` MP4 video wallpapers without buffering files in JVM heap |
| **Single-Track Lyrics Prefetch** | `2 s` debounced single-track RAM prefetch in `DockMusicPill` + `Unison` 15-min 404 cooldown | Near-`0 ms` lyrics on popup open with zero disk writes or bulk scraping |

---

## Security & Privacy by Design

All security boundaries are enforced in source code, automated CI (`scripts/check-maintenance.py --offline`), and verification suites—see [SECURITY.md](SECURITY.md) for the full threat model and permission breakdown:

- **Zero Secrets in Repository:** No keystores, passwords, tokens, cookies, API keys, personal paths, or private device IPs exist in Git. `build.ps1` passes signing secrets strictly via `apksigner` `env:` variables (`KEYSTORE_PASS`, `KEY_PASS`).
- **Loopback-Only User-Authorized ADB Auto-Bridge:** `LocalBridgeAutoStart` connects strictly to `127.0.0.1:5555` using a local RSA-2048 keypair in `filesDir` and requires explicit user approval through Android's system `"Allow USB debugging?"` dialog.
- **Hardened Ephemeral LAN Companion & Backup Allowlist:** `LanCompanionServer` lives only while `LanTransferDialog` is open, rejects non-RFC1918 peers, checks its 64-bit per-session URL token in constant time, sniffs magic bytes, and enforces hard size caps. `LauncherBackupPolicy` strictly allowlists 10 non-secret pref stores and strips any secret-like key fragment on both export and import.
- **HTTPS Allowlist, SSRF Guards & XXE-Safe Parsers:** `LiveLyrics.allowedHost` restricts lyric GETs to explicit HTTPS domains; TTML/QRC XML parsers block `DOCTYPE`, external entities, and oversized payloads; `SpotifyMediaBridge` cover URI fetching enforces `https://`/`content://`, DNS private-IP SSRF checks, ≤ `2` safe redirects, and a `2 MB` cap.
- **Supply-Chain Integrity:** Maven dependencies (`kuromoji-core`, `kuromoji-ipadic`, `snakeyaml`) are SHA-256 verified against [`libs/checksums.json`](libs/checksums.json) before every build and CI run.
- **Least-Privilege Runtime:** Zero `RECORD_AUDIO` permission; `KILL_BACKGROUND_PROCESSES` is invoked only on explicit user action and explicitly protects the active music player and system services.

---

## Repository Structure

```text
liquid-launcher/
├── src/                  # 104 Java overlay classes (Clear Glass UI, Control Center, LAN QR/Backup, RAM Cleaner, 4-Tier Media, 7-Source Lyrics, 60fps Stage)
├── native/               # Zero-dependency Rust + C JNI library (blur, icon recolour, GLESv2 video · 16 KB ELF)
├── bridge/               # Public MediaSession ADB helper (also bundled into classes2.dex for self-healing auto-start)
├── stubs/ & stubs-extra/ # 28 compile-time API stubs for the host launcher layer
├── libs/checksums.json   # Pinned SHA-256 digests for Kuromoji & SnakeYAML jars
├── scripts/              # env.ps1 (.env loader), fetch-libs.ps1 (verified downloader), check-maintenance.py (audit & provider health)
├── validation/           # 50 validation classes (CheckRunner, 4 pure-JVM host suites, 43 default ART suites, 2 opt-in live suites)
├── package-reading.py    # SHA-256 verifier & Kuromoji 8-file dictionary packager
├── build.ps1             # Parameterized build script (-CompileOnly, -SkipNative, or full signed APK)
├── .env.example          # Local configuration template (copy to gitignored .env)
├── CHANGELOG.md          # Release history
├── CONTRIBUTING.md       # Contribution guidelines & engineering rules
└── SECURITY.md           # Security, permissions & privacy policy
```

---

## Quick Start

### Prerequisites

| Tool | Required Version / Notes |
| :--- | :--- |
| **JDK** | JDK 17 (`javac`, `jar`, `java`; compiles to `-source 8 -target 8`) |
| **Android SDK** | `platform-tools`, `build-tools 35.0.0`, `platforms/android-35` |
| **Android NDK + Rust** | NDK `27.2.12479018` + Rust `1.85.1` (`armv7-linux-androideabi`, `aarch64-linux-android`) |
| **Python** | Python 3.8+ |
| **Optional (Full APK Packaging)** | `apktool.jar`, a locally supplied decompiled base APK directory (`work/`), and a signing `.keystore` stored **outside** the repository |

### 1. Fetch & Verify Pinned Libraries

```powershell
.\scripts\fetch-libs.ps1
```

Downloads `kuromoji-core-0.9.0.jar`, `kuromoji-ipadic-0.9.0.jar`, and `snakeyaml-2.7.jar` from Maven Central and verifies each against [`libs/checksums.json`](libs/checksums.json).

### 2. Configure Local Environment

```powershell
Copy-Item .env.example .env
# Edit .env with your local JDK, Android SDK, and (for full APK builds) apktool/keystore paths.
```

> Never commit `.env` or your `.keystore` file. Both are blocked by [`.gitignore`](.gitignore).

### 3. Build

```powershell
# Compile overlay only (Java + Rust/JNI + D8 DEX — no base work/ or keystore required):
.\build.ps1 -CompileOnly

# Skip Rust rebuild if native .so files are unchanged:
.\build.ps1 -CompileOnly -SkipNative

# Full APK packaging & signing (requires BASE_WORK_DIR, APKTOOL_JAR, KEYSTORE_* in .env):
.\build.ps1 -OutApk dist\LiquidLauncher.apk
```

### 4. Manual ADB Media Bridge (Optional)

Once installed, the launcher can self-start the bundled bridge via its one-time local loopback `"Enable bridge"` flow. To launch or stop the standalone bridge manually from a PC:

```powershell
.\bridge\build.ps1
.\bridge\start-bridge.ps1 -Tv 192.168.1.100:5555

# Stop cleanly when no longer needed (playback is unaffected):
.\bridge\stop-bridge.ps1 -Tv 192.168.1.100:5555
```

---

## Testing & On-Device Verification

Liquid Launcher ships with **4 pure-JVM host unit test suites** (no Android TV required) and **43 default on-device ART verification suites** (plus opt-in `-Live` media and `-LiveLyrics` network checks). On-device suites execute via `app_process` and automatically clean up `/data/local/tmp` when done:

```powershell
# 1. Offline security hygiene check (0 leaks, 0 forbidden binaries)
python scripts/check-maintenance.py --offline

# 2. Build overlay + bridge
.\build.ps1 -CompileOnly -SkipNative
.\bridge\build.ps1

# 3. Run pure-JVM host suites (no TV required: Fix155HostTest..Fix158HostTest)
.\validation\run-checks.ps1 -HostOnly

# 4. Run all 4 pure-JVM host suites + 43 offline ART suites on Android TV
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555

# Optional: include live TV MediaSession check or live parallel lyrics check
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555 -Live
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555 -LiveLyrics
```

### Continuous Integration & Upstream Health

- **CI Build & Security Audit ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)):** Runs on every push and pull request to verify zero leaked secrets/binaries (`scripts/check-maintenance.py --offline`), fetch and SHA-256 verify Maven libraries, compile all **104** Java overlay modules + bundled/standalone bridge + **50** validation classes against Android API 35, execute all **4** pure-JVM host test suites (`Fix155HostTest`–`Fix158HostTest`), package D8 DEX archives + Kuromoji dictionary resources, and run `cargo check --locked` on Rust `1.85.1`.
- **Weekly Lyric Provider Health Monitor ([`.github/workflows/provider-health.yml`](.github/workflows/provider-health.yml)):** Probes upstream public HTTPS lyric endpoints every Monday (and on manual `workflow_dispatch`) and publishes a latency/status summary. Run locally anytime with:
  ```powershell
  python scripts/check-maintenance.py
  ```

---

## Contributing & License

Contributions, bug reports, and performance improvements are welcome! Please read [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md) before opening a Pull Request.

Distributed under the **MIT License** — see [LICENSE](LICENSE) for details.
