<div align="center">

# Liquid Launcher

**A frameless Clear Glass UI, zero-dependency Rust + ARM NEON JNI engine, LAN QR transfer/backup hub, and 60fps Apple-inspired music stage for Android TV — under 1.8 MiB.**

[![CI Build & Security Audit](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml)
[![Lyric Providers Health](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml)
[![Version](https://img.shields.io/badge/release-v3.3--fix.191-0ea5e9?style=flat-square)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Download APK](https://img.shields.io/badge/Download-APK_(Android_TV)-2563eb?style=flat-square&logo=android&logoColor=white)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Android API](https://img.shields.io/badge/Android_TV-API_26%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#prerequisites)
[![Rust](https://img.shields.io/badge/Rust-1.85.1_NEON_(JNI)-f97316?style=flat-square&logo=rust&logoColor=white)](#architecture)
[![Page Size](https://img.shields.io/badge/ELF_Alignment-16_KB-6366f1?style=flat-square)](#key-features)
[![License: MIT](https://img.shields.io/badge/License-MIT-22c55e?style=flat-square)](LICENSE)
[![Security](https://img.shields.io/badge/Security-Policy-10b981?style=flat-square)](SECURITY.md)

**English** · [Tiếng Việt](README_VI.md)

[Screenshots](#screenshots) · [Features](#key-features) · [Architecture](#architecture) · [Performance](#performance--memory-engineering) · [Quick Start](#quick-start) · [Testing & CI](#testing--on-device-verification) · [Security](#security--privacy-by-design)

</div>

---

## Overview

**Liquid Launcher** is an Android TV launcher overlay engineered for **bright frameless Clear Glass**, **remote D-pad ergonomics**, **low-RAM living-room hardware (1.5–2 GB TVs)**, and **60fps fluidity**. It combines **102 Java overlay modules**, a **zero-dependency Rust + C11 ARM NEON SIMD JNI engine (`5` native source files)**, **28 host API stubs**, and **86 verification classes** (**25** pure-JVM host test suites + **59** default on-device ART suites + **1** opt-in live lyrics suite).

Since `v3.3-fix.171`, the standalone ADB shell bridge, Kuromoji Japanese dictionary, and procedural UI audio/WAV packs were removed—slimming the signed APK from `15.4 MB` down to **`1.75 MiB` (`-88.1%`)** while driving real-world background RAM on a 1.8 GB Android 10 Mali TV down to **`42–69 MiB` PSS** (`Java Heap ~2.7 MiB`, `Skia GPU 9.9 MiB`, `5 ms` p50 frame time).

> **Download & Repository Scope:** Ready-to-install signed APKs (with verified `SHA256SUMS.txt`) are published exclusively under **[GitHub Releases](https://github.com/Zewieee/liquid-launcher/releases/latest)**. This Git repository remains **100% source-only** (`src/`, `native/`, `stubs/`, `stubs-extra/`, `validation/`, and build/maintenance tooling)—never committing `.apk`/`.jar` binaries, decompiled `work/` assets, signing keystores, or local `.env` files. See [SECURITY.md](SECURITY.md) and [Quick Start](#quick-start).

---

## Screenshots

<div align="center">

### Frameless Clear Glass Home & Top Dock (`MODE_DOCK` 4-Capsule Visualizer)
![Liquid Launcher Home & Top Dock](docs/screenshots/home.jpg)

### 60fps Music Stage Popup
![Liquid Launcher Music Stage Popup](docs/screenshots/music-stage.jpg)
*Note: Captured on an earlier v3.3 build; `v3.3-fix.178`–`fix.185` refined the stage into a compact `816×458dp` floating card with a clean rounded poster, minimalist Apple-style single-baseline header + full-width pill timeline + floating transport glyphs, 2 visual modes (`Glass` / `Vinyl`), fixed white ink, and unified original-only lyrics with 1-pass ARM NEON Depth-of-Field bokeh.*

### Clear Glass Control Center (Native Rust/NEON Blurred Backdrop)
![Liquid Launcher Control Center](docs/screenshots/control-center.jpg)
*Note: `v3.3-fix.187` lightened the frosted glass palette, removed legacy dock opacity/audio clutter, and streamlined Settings into a clean 4-over-3 bento grid.*

</div>

---

## Key Features

### 1. Bright Frameless Clear Glass Home, Control Center & HWC Direct Video Wallpapers
- **Unified Clear Glass Material (`GlassPolicy`, `SingleMode`, `AppFocusGlass`, `DockGlass`, `WallpaperTheme`, `HomeDepthMotion`):** Frameless light-frosted Clear Glass across Home, Clock, Folders, Dialogs, and Control Center with automatic wallpaper palette tinting (`ClearGlass.shadow` legibility) and retired legacy dock band & refractive lens paths (`0 MB` lens overhead).
- **Single-Instance Home Guard (`HomeInstanceGuard`):** Locks `MainActivity` strictly to Android's `StackId=0 (home)` stack while keeping `singleTask` intact for `startActivityForResult` pickers—eliminating duplicate standard-stack instances on Android 10 (`Activities: 1`, `ViewRootImpl: 1`).
- **Zero-Drop HWC `DEVICE` Video Wallpapers (`WallpaperDirect`, `WallpaperRenderer`, `WallpaperVideo`, `LiveWallpaper`):** Plays steady-state MP4 wallpapers directly on a `SurfaceView` underlay (`0` dropped frames / `60.0 fps` via HWC `DEVICE` composition) while hibernating the GLESv2 transition EGL context (`WallpaperRenderer.hibernate()`), with `15 s` decoder-keep resume, automatic `90°`/`270°` rotation handling, and `4K` VDEC safety guards.
- **Curated Wallpaper Collection & Smooth Motion (`AvantGardePickers`, `WallpaperCollectionHelper`, `WallpaperMedia`, `WallpaperIntegrity`, `WallpaperTransitionCrop`, `PopupOptimizer`):**
  - 2 native pickers: **`Slices`** and **`Matrix`** (3-row hexagonal honeycomb).
  - 6 curated GLSL transitions (`random`, `fade`, `cinematic-drift`, `glass-sweep`, `soft-aperture`, `aurora-silk`).
  - Byte-exact duplicate detection across all `personal-*` and `wp-*` files on both scan and import (`LanTransferDialog` & local picker), full long-press `OK` deletion for launcher-owned wallpapers while strictly protecting external `/sdcard/Pictures`, `/sdcard/Download`, and USB originals.
  - Tuned deceleration curves (`PathInterpolator`) across dialogs, Control Center, Home tiles, dock, and Music Player, plus an optional **Ambient Idle Clock HUD** (`CrystalSoundEngine`).
- **3-Column Control Center, Folders & Device Info (`ReferenceControlPanel`, `ControlPanelHelper`, `AdjustmentMode`, `DeviceInfoDialog`, `DeviceInfoReader`, `AvatarStore`, `FolderUi`, `AppSearch`, `DockStats`, `FontChoice`, `FontImport`):**
  - Network shortcut, live **Device Info** dialog, Wallpaper preview tile, Clock/Date with custom Avatar, interactive D-pad **Backlight / Volume / Picture** rings, TV Inputs, Free RAM, TV Settings, Home, off-thread Folders/Search/Stats, and custom `.ttf`/`.otf` fonts.

### 2. Zero-Dependency Rust + C11 ARM NEON SIMD Engine (`native/`)
- **Zero-Copy Pixel-Lock Kernels (`lib.rs`, `backdrop.rs`, `pixels.rs`, `video.rs`, `pixels_jni.c`):**
  - **Music Backdrop Multi-Radius Box Blur (`blurBackdropNative`)** & **Lyrics DoF Alpha Bokeh (`blurAlphaNative`)**: ARM NEON SIMD operating directly on locked `AndroidBitmap` memory (`0 B` Java `int[]` allocation, `1.68 ms` Glass / `3.37 ms` dual-pass Vinyl — `7.4×` faster).
  - **18-Effect Planar `PhotoFx` (`photoFxNative`)**: Vectorized `float32x4_t` with Newton-Raphson `vrsqrteq_f32` (`8.3×` faster, eliminating `16.6–66.3 MB` Java Heap spikes on 1080p/4K photos).
  - **Fused Icon Plate BFS + Recolour (`transformBitmapNative` / `recolourNative`)**: Moves 4096-bin histogram, ray-march, and BFS flood-fill into reusable native scratch (`~653 KB` Java Heap saved per `256×256` icon).
  - **Fused Popup Blur + Dim (`blurAndDimNative`, `9.4×`)** & **3-Row Rotating NEON `sharpen` (`sharpenNative`, `5.6×`, bit-exact `-ffp-contract=off`)**.
  - **GLESv2 Video Transition Renderer (`drawNative`)** and explicit native scratch release (`trimNative -> lp_trim()`).
- **Hardened 16 KB ELF Binaries:** Built for `armeabi-v7a` and `arm64-v8a` with `-Wall -Wextra -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 -fvisibility=hidden -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -Wl,-z,relro,-z,now,-z,noexecstack` and an audited `NEEDED` allowlist (`libc.so`, `libdl.so`, `libm.so`, `liblog.so`, `libjnigraphics.so`, `libGLESv2.so`).

### 3. Wi-Fi QR Phone Transfer, Typed JSON Backup & Smart RAM Cleaner
- **Wi-Fi QR Phone Transfer Hub (`QrMatrixEncoder`, `LanCompanionProtocol`, `LanCompanionServer`, `LanTransferDialog`):**
  - Pure-Java **ISO/IEC 18004 QR encoder** (Versions 1–6, Byte mode, ECC-L GF(256) Reed-Solomon) directly inside Settings.
  - Ephemeral **LAN-only HTTP/1.1 server** (`ServerSocket(0)` bound strictly to the LAN interface while the dialog is visible) with RFC1918 peer filtering, DNS-rebinding `Host` validation, browser CSRF (`Origin`/`Sec-Fetch-Site`) blocking, constant-time 64-bit per-session URL token, bounded 3-worker pool, magic-byte file sniffing, and **64 KB direct-to-disk streaming** (`JPG`/`PNG`/`WEBP` ≤ `35 MB`, `MP4` ≤ `200 MB`, `.ttf`/`.otf` ≤ `20 MB`, JSON backup ≤ `1 MB`).
- **Typed JSON Backup & Restore (`LauncherBackupManager`, `LauncherBackupPolicy`):**
  - Exports/restores allowlisted `SharedPreferences` stores with full Android type fidelity, plus `app_folders.json` and `order.txt` (`tvhome-order 1`), blocking secret stores/keys and sandbox paths on both export and import.
- **Smart Music-Safe RAM Cleaner (`RamCleaner`, `RamCleanerPolicy`):**
  - Uses standard `KILL_BACKGROUND_PROCESSES` + `MemoryTrimmer` cache release while preserving the active playing/paused music app (`activeDirectPackageAndLabel()`), launcher, active IME, and core TV system services.

### 4. Zero-ADB Direct Media Discovery
1. **Direct `MediaSessionManager` & Idempotent Listener Registration (`SystemMediaSessions`):** Reads active sessions when `NotificationListenerService` is supported and registers `GuardRevival` idempotently so AndroidX Media3 1.11+ players (e.g. BitChord TV v1.11+) authorize direct controller binding with zero ADB bridge and zero background process spawns on low-RAM TVs.
2. **Zero-Cold-Start `Media3` & `MediaBrowserService` (`SpotifyMetadata.DirectHub`, `Media3SessionClient`, `GenericMediaBrowser`, `MochyMediaBrowser`):**
   - Binds with `bindFlags == 0` (never cold-starting closed apps), verifies `Binder.getCallingUid()`, caps incoming Parcels at `512 KB`, shares ref-counted connections across a `750 ms` Dock ↔ Popup grace window, and clears transient cooldowns on interactive Home/Popup wake.
3. **Dynamic Public Music Broadcasts (`PublicMusicBroadcasts`):** Zero-permission dynamic receiver restricted to real music player packages with `AudioManager.dispatchMediaKeyEvent` controls.

### 5. Minimalist 60fps Music Stage & Unified Depth-of-Field Lyrics
- **Compact `816×458dp` Floating Card (`MiniPlayer`, `MusicBackdropView`, `MusicStageEngine`, `MusicStageEffectView`):**
  - Clean rounded square album poster (zero overlaid badges), Apple-style single-baseline title + artist header, full-width pill progress bar with timestamps underneath, centered borderless transport glyphs (`◀◀ ▶ ▶▶`), and a subtle utility row (`Source · Glass/Vinyl · Open app`).
  - **2 Visual Modes (`Glass` & `Vinyl`)**: Zero-darkening 1:1 NEON blurred atmosphere (`ATMO_ZERO_DARKENING = true`), plus centered turntable Vinyl synced vertically with `leftShowcase` (drops to `0%` idle CPU when paused).
  - Fixed high-contrast **white ink** with soft shadow separation, zero status placeholder clutter, and a zero-permission `MusicVisualizerView` (`MODE_DOCK` 4 capsules / `MODE_STAGE` 28 capsules).
- **6-Source Adaptive Parallel Lyrics & Unified Display (`LiveLyrics`, `ExtraLyricSources`, `LyricSources`, `AggregateLyrics`, `ProviderLyrics`, `AppLiveLyrics`, `RubyLyricsView`):**
  - **Active keyless sources:** **LRCLIB**, **Better Lyrics TTML** (`lyrics-api.boidu.dev`), **LrcRed / BiniLyrics TTML**, **Unison** (15-min 404 cooldown), **KuGou Direct** (with `[offset:±ms]` support), and keyless **YouTube Music Lyrics** (strictly keyed on validated `youtubeId`), plus bilingual `"JP - EN"` half-title fallback and **App Live Lyrics** (5-line past history cascade for apps like BitChord TV).
  - **Unified Original-Only Whole-Line Stage:** Renders TTML, LRC, Plain, and App Live lyrics identically on one focal stage with smooth 1-pass ARM NEON optical Depth-of-Field bokeh (`0` `SkBlurMaskFilter` per frame, `0` Kuromoji dictionary RAM) and full `Plain` lyrics kept intact once network lookup settles.

---

## Architecture

```mermaid
flowchart LR
    subgraph TV["Android TV Home Overlay (Java · 102 modules)"]
        UI["Clear Glass Home, Dock & Control Center\n(HomeInstanceGuard · Folders · AppSearch · DockStats · RamCleaner)"]
        WALL["Wallpaper & HWC Direct Video\n(WallpaperLoads · WallpaperDirect · AvantGardePickers · WallpaperIntegrity)"]
        LAN["Wi-Fi QR & Backup Hub\n(QrMatrixEncoder · LanCompanionServer · LauncherBackupManager)"]
        STAGE["60fps Music Stage & DoF Lyrics\n(MiniPlayer · MusicBackdropView · MusicStageEffectView · RubyLyricsView)"]
        HUB["Zero-ADB Media, Lyrics & Memory Orchestrator\n(DirectHub · Media3SessionClient · LiveLyrics · MemoryTrimmer)"]
    end

    subgraph NATIVE["Rust + C11 ARM NEON JNI (libliquid_blur.so · 16 KB ELF)"]
        BLUR["NEON Backdrop, Alpha Bokeh, Dim, Sharpen & PhotoFx (backdrop.rs · pixels_jni.c)"]
        PIX["Icon Plate BFS & Recolour (pixels.rs)"]
        VID["GLESv2 Video Transition (video.rs)"]
    end

    subgraph INPUTS["Platform, LAN & Public APIs"]
        MEDIA["Zero-ADB Public Media APIs\n(Media3 · MediaBrowserService · SystemMediaSessions · Broadcasts)"]
        LYR["Active Keyless HTTPS Lyric Sources\n(Adaptive 2-Wave · Strict Host Allowlist)"]
        PHONE["LAN Phone Browser\n(Ephemeral RFC1918 + 64-bit Token + CSRF Guard)"]
    end

    MEDIA --> HUB
    LYR --> HUB
    PHONE <--> LAN
    HUB --> UI
    HUB --> STAGE
    UI --> NATIVE
    WALL --> NATIVE
    STAGE --> NATIVE
```

---

## Performance & Memory Engineering

Measured on a **1.8 GB Android 10 Mali TV (`armeabi-v7a`)** running `v3.3-fix.191`:

| Area | Implementation | Measured Impact |
| :--- | :--- | :--- |
| **Background Wallpaper Parking (`fix.191`)** | `WallpaperLoads.parkForBackground` swaps the 1080p bitmap for a `480×270` `RGB_565` standby (`259 KB`) `1.5 s` after `onStop` (or immediately on `level >= 60`), recycling the 1080p copy and seamlessly restoring on `onResume` (`0` black flash) | `Skia Image Texture` **`-50.5%`** (`15.66 → 7.75 MiB`), `Native Alloc` **`-27%`** (`23.4 → 17.0 MiB`) |
| **`Bitmap.Config.HARDWARE` & `ImageCache` (`fix.191`)** | Promotes static Home wallpapers to `HARDWARE` (`promoteForDisplay` with safe software-copy guards for sampling/GL/avatars) and caps `ImageCache` (`320×180` banner, `192px` icon, `2 MiB` LRU) | Background PSS **`42–69 MiB`**, `Java Heap ~2.7 MiB`, `Total GPU Cache 9.92 MiB` |
| **ARM NEON SIMD Pixel Kernels (`fix.175–178`)** | Zero-copy `AndroidBitmap_lockPixels` NEON kernels for backdrop blur, DoF alpha bokeh, 18-effect `PhotoFx`, icon plate BFS, popup `blurAndDim`, and 3-row `sharpen` | `1.68 ms` Glass / `3.37 ms` Vinyl blur (`7.4×`), `PhotoFx` `8.3×`, `blurAndDim` `9.4×`, `sharpen` `5.6×`, `0 B` Java `int[]` scratch |
| **HWC `DEVICE` Direct Video & EGL Hibernate (`fix.163–174`)** | Steady-state MP4 plays on `SurfaceView` underlay (`HWC DEVICE`), hibernating GLESv2 `EGLContext` while playing; `RubyLyricsView` eliminates all per-frame `SkBlurMaskFilter` | `0` dropped frames / `60.0 fps`, Home `doFrame` P50 `1.45 ms`, Launcher `gfxinfo` p50 `5 ms` |
| **Single-Instance Home & Zero-Bridge Slimming (`fix.171–177`)** | `HomeInstanceGuard` prevents duplicate Android 10 `MainActivity`; retiring ADB bridge, Kuromoji, and SFX WAVs eliminates extra daemon & heap overhead | APK **`1.75 MiB` (`-88.1%`)**, `Activities: 1`, `ViewRootImpl: 1`, `0` hidden-API reflection warnings |

---

## Security & Privacy by Design

All security boundaries are enforced in source code, automated CI (`scripts/check-maintenance.py --offline`), and verification suites—see [SECURITY.md](SECURITY.md) for the full threat model:

- **Zero Secrets in Repository:** No keystores, passwords, tokens, cookies, API keys, personal paths, or private LAN IPs exist in Git. `build.ps1` passes signing secrets strictly via `apksigner` `env:` variables (`KEYSTORE_PASS`, `KEY_PASS`).
- **Zero-ADB Media & IPC Hardening:** Media discovery uses only public Android interfaces (`Media3`, `MediaBrowserService`, `SystemMediaSessions`, `PublicMusicBroadcasts`), validates `Binder.getCallingUid()`, caps Parcels at `512 KB`, and filters real music packages.
- **Intent & File Sandbox Protection (`IntentSecurity`, `WallpaperMedia`):** Blocks Confused-Deputy launches on `market://launch` and hotkey targets; validates `file://` imports with blocked-prefix filtering, `Os.fstat` (`S_ISREG`), and `Os.readlink("/proc/self/fd/...")` against symlink/TOCTOU attacks; restricts long-press deletion strictly to launcher-owned `files/wallpapers/`.
- **Hardened Ephemeral LAN Companion & Backup Allowlist:** Binds strictly to the active LAN interface while `LanTransferDialog` is open, enforces RFC1918 peer checks, `Host` DNS-rebinding guards, `Origin`/`Sec-Fetch-Site` CSRF blocking, constant-time 64-bit URL tokens, magic-byte sniffing, and secret-key/path denylists in `LauncherBackupPolicy`.
- **HTTPS Allowlist & XXE-Safe Parsers:** `LiveLyrics.allowedHost` restricts lyric GETs to 6 explicit HTTPS hosts; TTML/QRC XML parsers block `DOCTYPE`, XXE, and oversized payloads.
- **Supply-Chain & Native Hardening:** `snakeyaml-2.7.jar` is SHA-256 verified against [`libs/checksums.json`](libs/checksums.json); `native/` uses zero external Rust crates and builds with stack canaries, `_FORTIFY_SOURCE=2`, Full RELRO, NX stack, hidden visibility, and 16 KB ELF alignment.

---

## Repository Structure

```text
liquid-launcher/
├── src/                  # 102 Java overlay classes (Clear Glass UI, Control Center, HWC Video, LAN QR/Backup, RAM Cleaner, Zero-ADB Media, 6-Source Lyrics)
├── native/               # Zero-dependency Rust + C11 ARM NEON JNI library (backdrop, alpha bokeh, PhotoFx, icon BFS/recolour, sharpen, GLESv2 video · 16 KB ELF)
├── stubs/ & stubs-extra/ # 28 compile-time API stubs for the host launcher layer
├── libs/checksums.json   # Pinned SHA-256 digest for SnakeYAML
├── scripts/              # env.ps1 (.env loader), fetch-libs.ps1 (verified downloader), check-maintenance.py (audit & provider health)
├── validation/           # 86 validation classes (CheckRunner, 25 pure-JVM host suites, 59 default ART suites, 1 opt-in live lyrics suite)
├── package-reading.py    # SHA-256 dependency verifier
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

Downloads `snakeyaml-2.7.jar` from Maven Central (with Google Maven mirror fallback) and verifies its SHA-256 digest against [`libs/checksums.json`](libs/checksums.json).

### 2. Configure Local Environment

```powershell
Copy-Item .env.example .env
# Edit .env with your local JDK, Android SDK, and (for full APK builds) apktool/keystore paths.
```

> Never commit `.env` or your `.keystore` file. Both are blocked by [`.gitignore`](.gitignore).

### 3. Build

```powershell
# Compile overlay only (Java + Rust/NEON JNI + D8 DEX — no base work/ or keystore required):
.\build.ps1 -CompileOnly

# Skip Rust rebuild if native .so files are unchanged:
.\build.ps1 -CompileOnly -SkipNative

# Full APK packaging & signing (requires BASE_WORK_DIR, APKTOOL_JAR, KEYSTORE_* in .env):
.\build.ps1 -OutApk dist\LiquidLauncher.apk
```

---

## Testing & On-Device Verification

Liquid Launcher ships with **25 pure-JVM host unit test suites** (no Android TV required) and **59 default on-device ART verification suites** (plus opt-in `-LiveLyrics` network checks). On-device suites execute via `app_process` and automatically clean up `/data/local/tmp` when done:

```powershell
# 1. Offline security hygiene check (0 leaks, 0 forbidden binaries)
python scripts/check-maintenance.py --offline

# 2. Build overlay
.\build.ps1 -CompileOnly -SkipNative

# 3. Run all 25 pure-JVM host suites (no TV required)
.\validation\run-checks.ps1 -HostOnly

# 4. Run all 25 pure-JVM host suites + 59 offline ART suites on Android TV
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555

# Optional: include live parallel lyrics network check
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555 -LiveLyrics
```

### Continuous Integration & Upstream Health

- **CI Build & Security Audit ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)):** Runs on every push and pull request to verify zero leaked secrets/binaries (`scripts/check-maintenance.py --offline`), SHA-256 verify Maven libraries, compile all **102** Java overlay modules + **86** validation classes against Android API 35, execute all **25** pure-JVM `*HostTest` suites, package D8 DEX archives, and run `cargo check --locked` on Rust `1.85.1`.
- **Weekly Lyric Provider Health Monitor ([`.github/workflows/provider-health.yml`](.github/workflows/provider-health.yml)):** Probes upstream public HTTPS lyric endpoints every Monday (and on manual `workflow_dispatch`) and publishes a latency/status summary. Run locally anytime with:
  ```powershell
  python scripts/check-maintenance.py
  ```

---

## Contributing & License

Contributions, bug reports, and performance improvements are welcome! Please read [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md) before opening a Pull Request.

Distributed under the **MIT License** — see [LICENSE](LICENSE) for details.
