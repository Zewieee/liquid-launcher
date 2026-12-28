# Changelog

All notable changes to the **Liquid Launcher** overlay are documented in this file.

## [3.3-fix.191] - 2026-12-28

### 4-Layer RAM & GPU Optimization (Background Wallpaper Parking, `HARDWARE` Bitmaps, Tighter `ImageCache`, Public-API Trim)
- **Background Wallpaper Parking (`WallpaperLoads`, `MemoryTrimmer`, `ControlPanelHelper`):** `1.5 s` after `onStop` (or immediately on `level >= 60`), decodes a `480×270` `RGB_565` standby placeholder (`259 KB`, 32× smaller) on `player.decoder`, recycles the 1080p bitmap, and restores the exact file seamlessly on `onResume` (`0` black flash, no rotation jump, no redundant crossfade).
- **`Bitmap.Config.HARDWARE` Still Wallpapers (`WallpaperLoads`, `WallpaperTheme`, `WallpaperTransitionCrop`, `AvatarStore`, `LiveWallpaper`):** Promotes static Home wallpapers to `HARDWARE` (`promoteForDisplay`), caches `WallpaperTheme.Tone` beforehand, recycles the software `ARGB_8888` copy immediately, and guards all pixel/GL/avatar read paths.
- **Tighter `ImageCache` Caps (`ImageCache`):** Lowered `MAX_BANNER` (`384×216 → 320×180`), `MAX_ICON_SIDE` (`256 → 192`), and LRU `LIMIT` (`3 → 2 MiB`).
- **Removed Blocked Hidden-API Reflection (`MemoryTrimmer`):** Deleted Android 10-denied `WindowManagerGlobal.trimMemory` reflection in favor of clean public-API cache/buffer release (`0` logcat hidden-API warnings).
- **Live TV Impact:** `Skia Image Texture` **`-50.5%`** (`15.66 → 7.75 MiB`), `Total GPU Cache` `17.83 → 9.92 MiB`, `Native Alloc` **`-27%`** (`23.4 → 17.0 MiB`), `gfxinfo` p50 `8 → 5 ms`, background PSS down to **`42–69 MiB`**.
- **Verification:** `25/25` JVM `*HostTest` suites + `59/59` ART suites (`Fix191Check` `26` cases, `hw_promoted=true` verified on TV).

## [3.3-fix.190] - 2026-12-27

### Full Owned Wallpaper Deletion With External Storage Protection
- **Owned-Path Deletion (`WallpaperMedia`, `WallpaperCollectionHelper`):** Replaced hardcoded `"personal-"` prefix checks with `WallpaperMedia.isOwnedWallpaperPath` / `WallpaperCollectionHelper.canDeleteEntry` & `deleteEntry`, unlocking long-press `OK` delete for all launcher-owned `files/wallpapers/*` images/MP4s (`personal-*` and `wp-*`) and legacy `files/live-wallpaper.mp4` while blocking deletion of external `/sdcard/Pictures`, `/sdcard/Download`, and USB files.
- **Clean Lifecycle:** Matches full-path `wallpaper_choice`, stops `LiveWallpaperPicker` when deleting an active MP4, removes owned byte-identical sibling duplicates, forgets `WallpaperIntegrity`, invalidates caches, and bumps `settings_revision`.
- **Verification:** `24/24` JVM `*HostTest` + `58/58` ART suites.

## [3.3-fix.189] - 2026-12-27

### Smoother Global Animations, Strict Wallpaper Deduplication & 6 Curated Transitions
- **Refined Motion Timing (`PopupOptimizer`, `ControlPanelHelper`, `MiniPlayer`, `RubyLyricsView`, `CrystalSoundEngine`, `WallpaperMotion`):** Switched to gentler deceleration curves (`PathInterpolator(0.16, 0.88, 0.24, 1.0)`), slowed dialogs/Control Center/tiles/dock/MiniPlayer/lyrics transitions by ~22–28%, and removed `OvershootInterpolator` jitter.
- **Byte-Exact Duplicate Blocking (`WallpaperCollectionHelper`, `WallpaperMedia`, `WallpaperGallery`, `LanTransferDialog`):** Deduplicates scans across all files and rejects duplicate imports (`personal-*`, `.jpg`/`.jpeg`, `.png`, `.webp`, `.mp4`) with a clear user notice.
- **6 Curated Transitions (`WallpaperTransitionCrop`):** Reduced `ALL_KEYS` from `15` to `6` smooth shaders (`random`, `fade`, `cinematic-drift`, `glass-sweep`, `soft-aperture`, `aurora-silk`).
- **Verification:** `23/23` JVM `*HostTest` + `57/57` ART suites.

## [3.3-fix.188] - 2026-12-27

### Streamlined Wallpaper Pickers (`Slices` & `Matrix`)
- Trimmed `AvantGardePickers` from 6 modes down to the 2 native pickers (`slices` and `geometric`/`Matrix`), removing ~1,000 lines of unused `StageView` canvas code while auto-migrating legacy prefs cleanly (`22/22` JVM + `56/56` ART).

## [3.3-fix.187] - 2026-12-27

### Brighter Frosted Control Center, Sound Engine Removal & Simplified Settings
- Lightened `WallpaperTheme.Tone` frosted glass palette (`ClearGlass.shadow` legibility), completely removed `SoundPool`/procedural WAV audio (`AudioOutput` & `sfx_steam` assets, `-256 KB` APK), retired legacy dock glass opacity controls, and removed unused reduced-motion/effects rows to form a 4-over-3 bento Settings panel (`21/21` JVM + `55/55` ART).

## [3.3-fix.186] - 2026-12-27

### Hardened Local `file://` Wallpaper Import on Android 10
- Restored importing new `/sdcard/Download` & USB images returned as `file://` URIs on Android 10 (`WallpaperMedia.copy`) with blocked-prefix filtering plus `Os.fstat(S_ISREG)` and `Os.readlink("/proc/self/fd/...")` symlink/TOCTOU protection (`20/20` JVM + `54/54` ART).

## [3.3-fix.178 – fix.185] - 2026-12-25 → 2026-12-27

### Apple-Style Minimalist Music Stage, Unified Original-Only Bokeh Lyrics & 2 Visual Modes
- **Stage Layout & Controls (`fix.178–185`):** Redesigned `MiniPlayer` into a balanced `816×458dp` floating card (`fix.179`, `fix.181`) with a clean unobstructed square poster, single-baseline title + artist header, full-width pill timeline with timestamps below, borderless Apple-style floating transport glyphs (`fix.184`), fixed crisp white ink (`fix.185`), and 2 stage modes (`Glass` & centered `Vinyl` synced to `leftShowcase`; `Drift` removed in `fix.183`).
- **Unified Lyrics & 1-Pass ARM NEON DoF Bokeh (`fix.178`, `fix.180`, `fix.182`):** Added `blurAlphaNative` NEON bokeh for peripheral lyric lines, unified TTML/LRC/Plain/AppLive rendering to original-only whole-line focus (`fix.180`), expanded `AppLiveLyrics` to 5 past lines, preserved full `Plain` lyrics after network lookup, added `"JP - EN"` bilingual fallback, and tightened tier-2 bokeh to 1 pass (`fix.182`).

## [3.3-fix.177] - 2026-12-19

### Single-Instance Home Guard on Android 10 (`HomeInstanceGuard`)
- Prevented Android 10 from spawning a duplicate `MainActivity` on the standard stack when launched from app drawers while retaining `singleTask` for `startActivityForResult` pickers (`StackId=0`, `Activities: 1`, saving `~34 MiB` duplicate-activity overhead).

## [3.3-fix.175 – fix.176] - 2026-12-19

### Full Rust + C11 ARM NEON SIMD Pixel Pipeline (`native/src/backdrop.rs`, `pixels.rs`, `pixels_jni.c`)
- Moved `MusicBackdropView` multi-radius blur (`1.68 ms` Glass / `3.37 ms` Vinyl, `7.4×`, `0 B` Java `int[]`), 18-effect planar `PhotoFx` (`8.3×`), `findPlate` BFS + icon `recolour` (`transformBitmapNative`), fused popup `blurAndDimNative` (`9.4×`), and 3-row rotating `sharpenNative` (`5.6×`, bit-exact `-ffp-contract=off`) into zero-copy ARM NEON JNI kernels (`940` ARMv7 / `377` ARM64 NEON instructions).

## [3.3-fix.173 – fix.174] - 2026-12-17

### Zero-ADB BitChord v1.11+ Media3 Support & 4-Layer GPU/VRAM Cuts
- **`fix.173`:** Added idempotent `GuardRevival` registration in `SystemMediaSessions` (zero background spawns on `low_ram`) + interactive cooldown reset in `GenericMediaBrowser` so BitChord v1.11+ Media3 connects directly without an ADB bridge.
- **`fix.174`:** Raised safe post-popup GPU scratch trim (`level=20`), replaced all 11 `SkBlurMaskFilter` paints in `RubyLyricsView` with font-cache shadows, added `WallpaperRenderer.hibernate()` during HWC Direct video playback, and capped `ImageCache` banner/icon dimensions (`-91%` oversized banner VRAM).

## [3.3-fix.172] - 2026-12-16

### 10-Skill Security, JNI/Rust, ANR & Regression Audit (17 TDD Fixes)
- Eliminated Rust uninitialized slice UB, switched to non-pinning `GetIntArrayRegion`, hardened native ELF flags (`-fstack-protector-strong`, `_FORTIFY_SOURCE=2`, Full RELRO, NX stack, hidden visibility), added `IntentSecurity`, `LanCompanionServer` DNS-rebinding/CSRF guards, `Media3SessionClient` UID + `512 KB` Parcel cap, and off-thread `FolderStore`/HTTP disconnect/Direct stop ANR fixes. Verified via 3 Perfetto traces (`doFrame` P50 `1.45 ms`, `0` frames `>16.7 ms`).

## [3.3-fix.170 – fix.171] - 2026-12-07 → 2026-12-16

### ADB Bridge & Kuromoji Removal (`-86.8%` APK Size) & Streamlined Lyric Sources
- **`fix.171`:** Permanently removed the standalone ADB shell bridge (`bridge/`, `LocalBridgeAutoStart`, `SpotifyBridgeProvider`) and Kuromoji IPADIC dictionary (`-13.38 MB` APK, `-32–38 MB` peak Java Heap, `-24.6 MB` bridge process PSS), keeping pure Kana matching (`~3 KB`) and zero-ADB direct media discovery.
- **`fix.170`:** Removed dead/keyed lyric sources (`SpotifyAccess`, `LyricsPlus`, duplicate `api.betterlyrics.org`) and hid Home decor behind full-coverage `MiniPlayer`.

## [3.3-fix.162 – fix.169] - 2026-12-06

### Zero-Drop HWC `DEVICE` Direct Video Wallpapers & Deep Codebase Audit
- **`fix.163–167`:** Added `WallpaperDirect` (`SurfaceView` underlay with `HWC DEVICE` composition — `0` dropped frames / `60.0 fps`, launcher CPU `58.3% → 1.4%`, GL mtrack `38.1 → ~20 MB`), `4K` VDEC PixelCopy noise guard, and `15 s` keep-decoder pause/resume with seamless frame seek.
- **`fix.162`, `fix.168–169`:** Fixed `MiniPlayer` poll ink overwrite, resolved 17 deep-audit stability/security items across LAN server, backup restore, folders, lyrics, and wallpaper deduplication (`WallpaperIntegrity`).

## [3.3-fix.161] - 2026-12-04

### Clean Empty Lyrics Stage & Adaptive Dark Ink on Bright/White Song Backgrounds
- **Remove Lyrics Status Placeholder Text (`RubyLyricsView`):**
  - Removed `statusMessage()` (`Finding lyrics…`, `Lyrics unavailable`, `No synced lyrics found`, `Instrumental`, `Play a track to see lyrics`) and `Waiting for playback position` placeholders; when no lyrics are present, the right lyrics stage draws `0` pixels cleanly.
- **Adaptive Dark-on-Light Foreground Ink (`MusicBackdropView`, `RubyLyricsView`, `MusicVisualizerView`, `MiniPlayer`):**
  - Added Rec.709 region brightness evaluation (`LIGHT_BG_LUMA_THRESHOLD = 168f`) independently for the bottom-left HUD and right lyrics column (`estimateRegionLumas` at `0 ms` on track/style change + exact `measureComposedLumas` off the real rendered backdrop across `Glass`, `Drift`, and `Vinyl`).
  - Automatically switches synced lyrics, Romaji, plain lyrics, word-sweep karaoke gradient shaders (`jpSweepDark`/`roSweepDark`), spotlight, title, artist, timestamps, `Timeline`, transport `Glyph` icons, bottom/bridge pills, dark-glass focus washes, and the 28-capsule `MusicVisualizerView` to deep black (`#0E1014`) with crisp light halos whenever the background is bright or white.
- **Verification:** Added `Fix161Check` (`34` Skia pixel & reflection cases) — **43/43** default ART suites (**8,472** assertions) + `LiveMediaCheck` (**24**) = **8,496/8,496** assertions passing on TV.

## [3.3-fix.160] - 2026-12-02

### Zero-Darkening 1:1 Music Stage Blur & Crisp Lyrics Text Shadows
- **Zero-Darkening Backdrop Blur (`MusicBackdropView`):**
  - Enabled `ATMO_ZERO_DARKENING = true`: `toneMapPixelsFast` extracts only dominant hue/saturation (`outDomHsv`) and preserves **100% of original blurred album RGB pixels**—removing HSV brightness capping, perceived-luma compression, unused `sWorkerH`/`sWorkerS`/`sWorkerMax` float scratch arrays, the right-column dark veil, and the bottom dark scrim across both cover-dissolve (`Glass`/`Drift`) and full-atmosphere (`Vinyl`) modes.
- **Legible Lyrics Over Bright Backdrops (`RubyLyricsView`):**
  - Added tight dark drop-shadows (`setShadowLayer`) to synced karaoke (`activeJpPaint`, `activeGlowPaint`, `activeSweepPaint`, `activeRoPaint`, `activeRoSweepPaint`, `inactiveJpPaint`, `inactiveRoPaint`) and `Plain` lyrics paints so white text remains sharp over bright pastel or white album art without dimming the backdrop.
- **Verification:** Added `Fix160Check` (`14` cases) and updated `Fix146ImproveCheck` worker-buffer reflection check — **42/42** default ART suites (**8,438** assertions) + `LiveMediaCheck` (**24**) = **8,462/8,462** assertions passing on TV.

## [3.3-fix.159] - 2026-12-02

### Music Stage Blur Brightness Lift (Superseded by Zero-Darkening in `fix.160`)
- **Brighter Atmosphere Tone-Mapping (`MusicBackdropView`):** Lifted blurred backdrop HSV value range (`0.32..0.72`), introduced perceived-luma floor (`ATMO_LUMA_FLOOR = 64f`), raised soft knee (`124f`), lightened right/bottom scrims, and brightened `drawIdleGlass`.
- **Verification:** Added `Fix159Check` — **41/41** default ART suites (**8,433** assertions) + `LiveMediaCheck` (**24**) = **8,457/8,457** assertions passing.

## [3.3-fix.158] - 2026-12-02

### Sharper Cover Margin, Single-Row Stage Controls & Sleep Timer Removal
- **Less Blur Bleed Into Cover Art (`MusicBackdropView`):** Shifted `COVER_FADE_START_FRAC` from `0.36f` (`22.1%` width) to **`0.62f`** (`38.1%` untouched sharp cover art), replaced `pow(1 - s, 1.15)` with pure C2 quintic smootherstep (`1 - s`), and pushed `RIGHT_VEIL_START_FRAC` to `0.50f`.
- **Unified Bottom Control Strip (`MiniPlayer`):** Moved `stageStyleButton` (`✦ Glass` / `✦ Vinyl` / `✦ Drift`) into the bottom `actionRow` (`leftBottom` widened `438dp → 464dp`) so all 6 controls sit on one D-pad row (`Previous · Play/Pause · Next · Source ▾ · ✦ Style · ↗ Open app`), removing `topUtilityRow` and leaving the top artwork area clear (with conditional `bridgeButton` tucked top-left and `View.GONE` when persistently authorized).
- **Sleep Timer Removed:** Deleted `MusicSleepState.java` and `MusicSleepTimer.java` and removed all sleep hooks, dock badges, and dialogs from `MiniPlayer`, `DockMusicPill`, and `SpotifyMetadata` while retaining `activeBridgePackageAndLabel()` for `RamCleaner`.
- **Verification:** Added `Fix158HostTest` and `Fix158Check` — **40/40** default ART suites + `LiveMediaCheck` = **8,444/8,444** assertions passing.

## [3.3-fix.157] - 2026-12-01

### Lighter Music Backdrop Blur, Clean Full-Height Lyrics UI & Aurora Removal
- **Lighter, Crisper Backdrop Blur (`MusicBackdropView`):** Raised atmosphere resolution from `160×90` to **`240×135`** and cut blur passes to `ATMO_BLUR_RADIUS = 8, passes = 2` (`Glass`/`Drift`) and `FULL_ATMO_BLUR_RADIUS = 14/2 + post 7/2` (`Vinyl`).
- **Decluttered Lyrics Stage (`MiniPlayer`, `RubyLyricsView`):** Removed the manual `Sync` (`lyricOffsetButton`), `Sources +` (`lyricAccess`), `Spotify +` (`spotifyAccess`), and `Lyrics` picker (`lyricFind`) buttons plus the `lyricCredit` / `creditRow` footer, expanding synced lyrics to full right-column height (`bottomClear = 12dp`) while keeping automatic 7-source lyrics, Kuromoji Romaji, and BitChord live lyrics active under the hood.
- **3 Clean Stage Modes (`MusicStageEngine`, `MusicStageEffectView`):** Removed `Aurora` (`STYLE_AURORA`), keeping **Glass (`0`)**, **Vinyl (`1`)**, and **Drift (`2`)** with automatic preference migration (`stage_style` → `stage_style_v2`, mapping legacy `2 → 0` and `3 → 2`).
- **Verification:** Added `Fix157HostTest` and `Fix157Check` — **39/39** default ART suites + `LiveMediaCheck` = **8,239/8,239** assertions passing.

## [3.3-fix.156] - 2026-12-01

### Typed JSON Backup & Restore, Wi-Fi QR Phone Transfer Hub & Smart Music-Safe RAM Cleaner
- **Full Configuration Backup & Restore (`LauncherBackupPolicy`, `LauncherBackupManager`):**
  - Exports and restores **10 allowlisted `SharedPreferences` stores** (`launcher_settings`, `launcher_font`, `crystal_ui_sound`, `wallpaper_icon_theme`, `wallpaper_collections`, `wallpaper_rotation`, `live_wallpaper`, `liquid_music_stage`, `liquid_lyric_choices`, `liquid_lyric_offsets`) with exact Android type fidelity (`b/i/l/f/s/ss`), plus `app_folders.json` and `order.txt` (`tvhome-order 1` validated).
  - Enforces a strict secret-store and key-fragment denylist (`token`, `cookie`, `secret`, `private`, `sp_dc`, `password`, `auth`, `rsa_`) on both export and tampered import, plus cross-device fallback for missing local fonts or live video wallpapers.
- **Wi-Fi QR Phone Transfer & Backup Hub (`QrMatrixEncoder`, `LanCompanionProtocol`, `LanCompanionServer`, `LanTransferDialog`, `FontImport`, `SettingsIconPanel`, `ControlPanelHelper`):**
  - Built-in pure-Java **ISO/IEC 18004 QR generator** (Versions 1–6, Byte mode, ECC-L GF(256) Reed-Solomon, best-mask 0–7).
  - Ephemeral **LAN-only HTTP/1.1 server** (`ServerSocket(0)`), active only while `LanTransferDialog` is open, enforcing RFC1918 peer IP checks, constant-time 64-bit random session URL token verification, 3-worker cap, magic-byte file sniffing, and **64 KB direct-to-disk streaming** (`JPG`/`PNG`/`WEBP` ≤ `35 MB`, `MP4` ≤ `200 MB`, `.ttf`/`.otf` ≤ `20 MB`, JSON backup ≤ `1 MB`).
- **Smart Music-Safe RAM Cleaner (`RamCleanerPolicy`, `RamCleaner`, `ReferenceControlPanel`, `DeviceInfoDialog`, `DeviceInfoReader`):**
  - Added `Free RAM` / `Dọn RAM` action in Control Center and `DeviceInfoDialog` (`KILL_BACKGROUND_PROCESSES` + `MemoryTrimmer` trim), explicitly preserving the active playing/paused music app, launcher, active IME, and core Android TV / Google TV / Xiaomi TV services.
- **Verification:** Added `Fix156HostTest` and `Fix156Check` — **38/38** default ART suites passing.

## [3.3-fix.155] - 2026-12-01

### Liquid Glass Stage Visual Modes & Explicit Non-Toggling Media Pause
- **Stage Visual Engine (`MusicStageEngine`, `MusicStageEffectView`, `MusicBackdropView`, `MiniPlayer`):**
  - Introduced zero-permission, zero-per-frame-allocation stage visual modes (`Glass`, `Vinyl` rotating turntable + tonearm, `Drift` breathing glass halos + 36 floating bokeh motes, and an initial `Aurora` mode later removed in `fix.157`).
- **Explicit Non-Toggling `KEYCODE_MEDIA_PAUSE (127)` (`MediaSources`, `SpotifyMediaBridge`, `MochyMediaBrowser`, `PublicMusicBroadcasts`):**
  - Wired strict playing-only `KEYCODE_MEDIA_PAUSE` handling across all media transport backends (`MediaSources.supports(actions, 127, playing)`).
  - *(Note: An initial Sleep Timer added in `fix.155` was subsequently removed in `fix.158`.)*
- **Verification:** Added `Fix155HostTest` and `Fix155Check` — **37/37** default ART suites passing.

## [3.3-fix.154] - 2026-12-01

### Fix PTY `SIGHUP` Bridge Death, Verify `alwaysAllow` Persistence & 0ms Bridge Wakeup
- **Detached `setsid` Launch & Real Readiness Verification (`LocalBridgeAutoStart`):**
  - Fixed the ADB v1 `shell:` PTY race where closing the socket immediately after `nohup ... &` sent `SIGHUP` to the child process group before `app_process` booted ART (leaving a 0-byte log and dead bridge). Now detaches cleanly with `trap '' HUP` + `setsid`, waits inside the shell until both `SPOTIFY_BRIDGE_READY` and `pidof liquid_spotify_bridge` are live (`BRIDGE_READY` vs `BRIDGE_FAILED`), and verifies `SpotifyBridgeProvider.isConnected()` before reporting success.
  - Added non-interactive 2nd-connection `probeAlwaysAllow()` verification (`AUTH_SIGNATURE` only, zero 2nd dialog) returning `STATUS_STARTED_ONCE` when the user approved USB debugging without checking `"Always allow"`, plus fast boot-window retry backoff (`4s -> 12s -> 30s`).
- **Instant Wakeup & Persistence Pill (`SpotifyBridgeProvider`, `SpotifyMetadata`, `MiniPlayer`):**
  - Added `CopyOnWriteArrayList` connect listeners on `SpotifyBridgeProvider` so `SpotifyMetadata` refreshes Dock & Music Player in `0 ms` on bridge attach.
  - Added `MiniPlayer.bridgeButtonMode(connected, authorized)`: displays `"Auto on boot"` / `"Lưu tự bật"` when connected without verified persistent approval (allowing 1-time `"Always allow"` setup prior to reboot) and hides cleanly once both connected and authorized.
- **Verification:** Added `Fix154Check` (`26` cases, including a real loopback TCP `MockAdbd` server covering 5 E2E scenarios) — **36/36** default ART suites (**7,092** assertions) + `LiveMediaCheck` (**24**) = **7,116** assertions passing.

## [3.3-fix.153] - 2026-11-29

### Self-Healing Local ADB Loopback Auto-Bridge & Cover Art URI Support
- **Local ADB Loopback Auto-Bridge (`LocalBridgeAutoStart`, `SpotifyBridgeProvider`, `SpotifyMetadata`, `MiniPlayer`, `build.ps1`):**
  - Bundled `local.launcherbridge.SpotifyMediaBridge` directly into `classes2.dex` inside `base.apk` so `app_process` launches the exact version-matched bridge straight from `base.apk` without stale external DEX files.
  - Added a pure-Java, zero-dependency ADB v1 loopback (`127.0.0.1:5555` only) client with private RSA-2048 keypair (`filesDir`), AOSP 524-byte Montgomery `RSAPublicKey` encoding, and PKCS#1 v1.5 SHA-1 DigestInfo token signing.
  - Added a conditional `"Enable bridge"` / `"Bật cầu nối"` pill in `MiniPlayer` (hidden whenever the bridge is connected) for one-time user approval via Android's standard `"Allow USB debugging?"` dialog; thereafter, `SpotifyMetadata` silently re-launches the bridge after TV reboots with zero PC needed.
- **Future-Proof Cover Art URI & Zero-Actions Defense (`MediaSources`, `SpotifyMediaBridge`, `MochyMediaBrowser`):**
  - Added `SpotifyMediaBridge.extractArtUri(MediaMetadata)` supporting `ALBUM_ART_URI`, `ART_URI`, `DISPLAY_ICON_URI`, and `MediaDescription.getIconUri()` with an asynchronous bounded daemon fetcher (`<= 2 MB`, 4-entry LRU, strict `https://`/`content://` scheme + DNS SSRF checks + up to 2 safe HTTPS redirect hops) — restoring album art for modern Media3 players that omit in-binder `Bitmap`s (e.g. BitChord v1.10.1).
  - Added `MediaSources.effectiveActions(declaredActions, playbackState)` preserving explicit action bitmasks strictly while providing Play/Pause/Skip fallback (`566L`) when an active playing/paused/buffering player omits `actions` (`0L`).
- **Verification:** Added `Fix153Check` (`42` cases) — **35/35** default ART suites (**7,066** assertions) + `LiveMediaCheck` (**24** cases) = **7,090** assertions passing.

## [3.3-fix.152] - 2026-11-29

### Zero-Cold-Start Media Probing & Low-RAM TV Popup Spike Reduction
- **Bridge-Healthy Short-Circuit (`SpotifyMetadata`):** Added `SpotifyMetadata.needsDirectFallback(connected, version, sourceCount)` so `DirectHub` (`GenericMediaBrowser`/`MochyMediaBrowser`) is no longer started when the shell bridge is healthy and simply reports 0 active sessions—eliminating 60-second background cold-start thrashing of closed media/file apps on low-RAM TVs.
- **Zero-Cold-Start Service Probing (`Media3SessionClient`, `GenericMediaBrowser`, `MochyMediaBrowser`):**
  - Removed `Context.BIND_AUTO_CREATE` (`Media3SessionClient.bindFlags() == 0`) so closed players are never cold-started in bridge-absent mode; only already-running `PlaybackService` instances bind.
  - Added non-creating `flags = 0` service probes before calling legacy `MediaBrowser.connect()` (which hardcodes `BIND_AUTO_CREATE` inside AOSP), restricted legacy fallback via `shouldFallbackToLegacy()` strictly to `DISCONNECT_MISSING_TOKEN` (running permissive Media3 <1.4), skipped non-media packages (`shouldDiscoverPackage()`) unless recent/last-connected, and escalated rejection backoff to `5m -> 30m`.
- **Popup RAM Spike Reduction (`MemoryTrimmer`, `MiniPlayer`):**
  - Added `MemoryTrimmer.trimBeforePopup(Activity)` before constructing `MiniPlayer` to shed idle off-screen caches and unlocked Skia scratch buffers (`flushGpuCaches(10)`) without touching active Home EGL surfaces or cached lyrics/backdrop.
  - Reduced `MiniPlayer.ARTWORK_DECODE_CAP` from `1024` to `768` (matching `MusicBackdropView`'s `718px` rendered cover height) and flushed unlocked GPU scratch buffers after dialog dismiss.
- **Verification:** Added `Fix152Check` (`27` cases) — **34/34** default ART suites (**7,024** assertions) passing.

## [3.3-fix.151] - 2026-11-29

### Zero-`dex2oat` Verification, `LiquidGlassRoot` De-Thrash & Tier-4 Public Music Broadcasts
- **Tier-4 Zero-ADB Music Discovery (`PublicMusicBroadcasts`, `SpotifyMetadata`):** Added a dynamic, zero-permission `BroadcastReceiver` (registered only while `DirectHub` is active, never waking in background) supporting standard public music broadcasts (`com.spotify.music.metadatachanged`/`playbackstatechanged`, `com.miui.player.*`, `com.android.music.*`, `com.htc.music.*`, `fm.last.android.*`) with Spotify track ID extraction, seconds/ms duration normalization, 15-minute stale-pause expiry, and `AudioManager.dispatchMediaKeyEvent` transport controls (`Play/Pause`, `Next`, `Previous`).
- **`LiquidGlassRoot` & `GlassPolicy` De-Thrash:** Stopped spawning the idle `LiquidGlassRoot` worker thread, bypassed per-frame `dispatchDraw` surface scans and per-D-pad `ValueAnimator` allocations in host smali, and converted `GlassPolicy.pulse` into a zero-op ABI stub.
- **Host Smali `dex2oat` Fix:** Fixed the register type clash in `AppLibraryDialog.label(ResolveInfo)` so `cmd package compile -m speed` completes with zero verification errors.
- **CI & Verification:** Upgraded `actions/setup-python@v6` (zero Node.js 20 deprecation warnings across all workflows); added `Fix151Check` (`21` cases) — **33/33** default ART suites (**6,997** assertions) passing.

## [3.3-fix.150] - 2026-11-29

### Liquid Glass Retirement, Parallel Pipelines & Live-Wallpaper Adaptation
- **Liquid Glass Retirement (`SingleMode`, `FastPixelOps`, `RustPixels`, `native/src/pixels.rs`, `native/src/pixels_jni.c`, `native/build.ps1`):**
  - Retired the refractive Liquid Glass lens path while preserving frosted Clear Glass across Dock, Clock, and App Tiles; bumped `SingleMode` to migration `v2` migrating legacy style `0 -> 1` while keeping explicit `2` (`No band` / `Transparent`) intact.
  - Removed `lens_kernel`, `LensKernel`, `s_lens_out`, `lp_lens`, `Java_local_launcherfix_RustPixels_lensNative`, `RustPixels.lens`, and `FastPixelOps.lensJava`/`sampleChannelFast`, keeping zero-allocation ABI no-op stubs on `FastPixelOps.renderLens`/`fillGeometry` (`libliquid_blur.so` `-4,680 B` arm64 / `-4,272 B` armv7, `0 MB` `Shamsi` lens allocations).
- **Parallel Thumbnail & Lyric Pipelines (`WallpaperThumbLoader`, `LyricCandidates`):**
  - Upgraded `WallpaperThumbLoader` from serialized single-job decoding to bounded parallel workers (`MAX_IN_FLIGHT = 2..3`) with stat-keyed fast cache invalidation (`path|lastModified|length`).
  - Added an auto-expiring 3-thread `SEARCH_IO` pool in `LyricCandidates` to fan out `LRCLIB`, `LrcRed`, and `KuGou` manual candidate searches concurrently under a 7s deadline.
- **Live-Wallpaper Theme Sync, MP4 Rotation & UI Responsiveness (`WallpaperTheme`, `WallpaperIcons`, `LiveWallpaper`, `WallpaperVideo`, `ReferenceControlPanel`, `ControlPanelHelper`, `FolderUi`):**
  - Prioritized `LiveWallpaper.preview()` over static `player.current` and triggered immediate theme/icon refresh after live video wallpaper completion.
  - Added `MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION` handling in `WallpaperVideo` (`readRotation`/`isQuarterTurn`) to swap display aspect dimensions on 90°/270° rotated MP4s.
  - Queried `AudioManager.getStreamMaxVolume(STREAM_MUSIC)` dynamically in `ReferenceControlPanel.Ring`, eliminated nested `.withLayer()` allocations + added reduced-motion gating in `ControlPanelHelper`, and offloaded `FolderStore` writes off the UI thread onto `FolderUi.WORK`.
- **CI & Verification:** Upgraded GitHub Actions workflows to Node 24-compatible `actions/checkout@v5` and `actions/setup-java@v5`; added `Fix150Check` (`25` cases) — **32/32** default ART suites (**6,976** assertions) passing.

## [3.3-fix.149] - 2026-11-29

### Codebase-Wide Audit, Concurrency/Resource Hardening & Dead-Code Cleanup
- **Native JNI & Wallpaper Pipeline Hardening (`pixels_jni.c`, `pixels.rs`, `video.rs`, `FastPixelOps`, `WallpaperRenderer`, `WallpaperVideo`, `WallpaperThumbLoader`, `AvantGardePickers`):**
  - Added `pthread_mutex_t s_scratch_lock` guarding `s_icon_out`/`s_lens_out` across `lp_icon`, `lp_lens`, and `lp_trim` against concurrent `MemoryTrimmer` frees; cleared pending JNI exceptions on all error returns; drained stale `glGetError()` before frame-1 GL draw in `video.rs`; widened `RustVideo.draw` catch to `Throwable`.
  - Removed the dead `specular[]` JNI buffer path and transparent-pixel overwrite; plugged EGL/Surface/`MediaPlayer` error leaks and added a 350ms/6-frame presentation safety cap; snapshotted file timestamps in `pruneDiskCache()` before sorting; sub-stepped `AvantGardePickers` fade springs and added API < 30 `MediaStore` sort compatibility.
- **Media Discovery, Bridge & Player Polish (`SpotifyMetadata`, `SystemMediaSessions`, `Media3SessionClient`, `GenericMediaBrowser`, `SpotifyMediaBridge`, `MiniPlayer`, `MusicBackdropView`, `HeroArtLoader`):**
  - Prevented live `GenericMediaBrowser` tracks from being suppressed while `MochyMediaBrowser` connects; broke the manual-source disconnect deadlock; started `system` before falling back in `DirectHub.hold()`.
  - Made `SystemMediaSessions.started` `volatile`, matched short component names in `containsComponent()`, extracted `spotifyId` in `MochyMediaBrowser.snapshot()`, added `BIND_WAIVE_PRIORITY` + idle slot eviction, and ordered `IContentProvider.call` reflection newest-API-first (`Android 12+ -> 11 -> 10 -> 8-9`).
  - Fixed rapid-skip `MusicBackdropView` `previousComposed` recycle race, `HeroArtLoader` recycled-bitmap end-actions, `MiniPlayer` child-dialog focus handoffs, and `SpotifyAccess` background disconnect/cookie wipe.
- **Lyrics, Romaji & Karaoke Fixes (`LiveLyrics`, `ExtraLyricSources`, `LyricSources`, `LyricCandidates`, `ProviderLyrics`, `TimedLyrics`, `EnhancedLrc`, `Lyrics`, `LyricMatch`, `JapaneseRomaji`, `AppLiveLyrics`, `RubyLyricsView`, `LyricsAccess`):**
  - Protected `CACHE` from cancelled manual romaji / `sPrefetcher` clobbering, unified `runAdaptiveRace` onto monotonic `elapsedRealtime()` with HTTP cleanup on early exit, and capped `Retry-After` delays at 5 minutes.
  - Eliminated Android `JSONObject.optString` `"null"` coercion via `jsonText()`, switched `ExtraLyricSources` to `android.util.Base64`, fixed `stripKugouNoise`, accepted unquoted YAML `version: 1.0` & null optional fields in `TimedLyrics`, stripped BOM/`[offset:]`, enabled pure-Kanji bilingual dedup & non-greedy `CV` stripping, and restricted `っ` gemination to ASCII consonants.
- **Control Center, Sound, Home/Folders & Cleanup (`CrystalSoundEngine`, `ControlPanelHelper`, `AdjustmentMode`, `PopupOptimizer`, `SettingsIconPanel`, `TileLoader`, `FontImport`/`FontChoice`, `ImageCache`, `FolderTiles`/`FolderUi`/`Catalog`):**
  - Eliminated Dock/Settings/AdjustmentMode D-pad focus traps, moved SFX synthesis/unloading onto `SFX_WORKER` with `sPreloadGen` cancellation, added `stopAmbient` lifecycle cleanup, fixed `sCachedPanels`/`shot`/`SHOT_LOCK`/telemetry races and `"%"` label corruption.
  - Fixed `TileLoader` `lastFocusedKey` bounds check and stranded pending loads, `FontImport.picking` stickiness, `ImageCache.invalidate`, and `FolderTiles` `priorDocked=-1` preservation.
  - Removed dead `DepthMotionMath.java`, 3 unused host stubs, 17 orphan validation scripts, `TrailingChevronBadgeDrawable`, dead `CrystalSoundEngine`/`WallpaperCollectionHelper` helpers, and redundant `WRITE_EXTERNAL_STORAGE`.
- **Verification:** Added `Fix149AuditCheck` (`42` cases); **31/31** default ART suites (**6,951** assertions) passing.

## [3.3-fix.148] - 2026-11-29

### Multi-Tier Media Discovery & AndroidX Media3 Support
- **Zero-Dependency AndroidX Media3 Client (`Media3SessionClient`):** Directly binds public `androidx.media3.session.MediaSessionService` / `MediaLibraryService` players (such as BitChord TV 1.10.1+, Metrolist, InnerTune, OuterTune, RiMusic, etc.), performs the standard `IMediaSessionService.connect` handshake, and extracts the platform `MediaSession.Token` (`ConnectionState.FIELD_PLATFORM_TOKEN`) for live metadata & transport controls without requiring legacy `MediaBrowser.onGetRoot()` approval or an ADB bridge.
- **Direct System `MediaSessionManager` Reader (`SystemMediaSessions`):** Reads all active `MediaSession`s directly inside the launcher on non-low-RAM Android TV devices where `NotificationListenerService` access is enabled, backing off cleanly on low-RAM firmware without log spam.
- **Eliminated `GenericMediaBrowser` Retry Storm & Merged Direct Sources:** Fixed `GenericMediaBrowser.discover()` immediately retrying cooled-down services (~60/sec Binder loop) and skipping new players when an idle slot existed; added progressive cooldowns (`15s` → `60s` for players, `5m` for non-players), expanded capacity to 6 concurrent players, and merged Mochy + Generic sources into one `Source` picker list.
- **Title-Aware Session Priority & `CharSequence` Support (`MediaSources`, `SpotifyMediaBridge`, `MochyMediaBrowser`):** Added `MediaSources.choose(..., hasTitle, preferred)` so empty-title idle video sessions never hijack Auto focus from a real music player; switched bridge metadata reads to `getText()` (`CharSequence`-safe) and added `MediaDescription.getIconBitmap()` artwork fallback.
- **Verification:** Added `Fix148MediaDiscoveryCheck` (30/30 default ART suites passing).

## [3.3-fix.147] - 2026-11-27

### UI Bugfix (`MiniPlayer`)
- **Unclipped Music Play/Pause & Control Rows (`MiniPlayer`):** Disabled child/padding clipping (`MiniPlayer.unclipped(...)`) across `controlsHud`, `progressRow`, `actionRow`, `creditRow`, and the timing-offset dialog row so the focused `44dp` circular Play/Pause button (`1.08x` scale + `-1.5dp` lift) and bottom pills are never sliced at the top or bottom edges.
- **Exact Fractional-Density Circle Radius & Timeline Thumb Clearance:** Derived transport button corner radii directly from pixel diameter (`diameter * 0.5f`) and increased focused `Timeline` horizontal padding from `5.5dp` to `7.0dp` so the `6.8dp` thumb halo stays unclipped at `0%` and `100%`.
- **Verification:** Added `Fix147PlayClipCheck` (29/29 default ART suites passing).

## [3.3-fix.146] - 2026-11-23

### Codebase-Wide Performance & Reliability (Rust/JNI + Java)
- **Lens RAM Release & Single-Pass Native Kernel (`FastPixelOps`, `pixels.rs`, `pixels_jni.c`, `lib.rs`):** `FastPixelOps.trimMemory` now frees `Shamsi` lens source/result buffers (~4 MB when backgrounded); `pixels.rs` folds finite/bounds validation into a single pass (eliminating `5 × W × H` per-frame pre-scans); `pixels_jni.c` reuses C output buffers and frees them via `RustBlur.trimNative -> lp_trim()`.
- **Shared Static `LiveLyrics` Worker Pools:** Replaced per-instance `LiveLyrics` thread pools with shared auto-expiring static `WORKER` and `IO_POOL` executors, eliminating 9-thread spawn/teardown churn per popup session.
- **`O(1)` Artwork Revision Cache (`MochyMediaBrowser`, `SpotifyMetadata`):** Added a 4-slot `RevisionSlot` ring cache keyed by `Bitmap.getGenerationId()`, reducing steady-state 1s metadata polls to `0` `Bitmap.getPixel` JNI calls and `0` `SHA-256` allocations.
- **Zero-JNI 60fps Karaoke Sweep (`RubyLyricsView`):** Cached cumulative codepoint prefix advances (`cpMetrics`) in `Cell.prefixWidth` so word-synced karaoke rendering makes `0` per-frame `Paint.measureText` JNI calls.
- **Streaming `sharpen` & Single-Pass HSV Backdrop (`FastPixelOps`, `MusicBackdropView`):** Rewrote `FastPixelOps.sharpen` with rotating 3-row buffers (`-66.7%` `Bitmap.getPixels` JNI calls, bit-exact), folded redundant JNI pre-blurs into `boxBlurAndToneMapWorker`, and reused single-pass HSV worker buffers.
- **Adaptive `Unison` 404 Cooldown (`LiveLyrics`):** Added a 15-minute cooldown after 2 consecutive HTTP `404` responses from `unison.betterlyrics.org` with dynamic `expectedFast`/`expectedWord` race counts.
- **Resilient Japanese Ruby Conversion (`JapaneseRomaji`):** Preserved romaji annotations for known Japanese tokens on lyric lines containing rare/unknown Kanji while keeping `alias()` strict for title matching.
- **Verification:** Added `Fix146ImproveCheck` (28/28 default ART suites, 6,838 assertions passing).

## [3.3-fix.145] - 2026-11-22

### Performance & Architecture
- **Zero-Rebind Media Discovery (`SpotifyMetadata.DirectHub`):** Shared ref-counted `MochyMediaBrowser` and `GenericMediaBrowser` sessions with a `750 ms` grace handoff between Dock and Music Popup.
- **Auto-Expiring Worker Pools & Unified Memory Trimming:** Switched 4 background single-thread executors to `ThreadPoolExecutor` with `allowCoreThreadTimeOut(true)`. Expanded `MemoryTrimmer` coverage to `WallpaperTheme`, `LiveLyrics`, `SpotifyMetadata`, `WallpaperThumbLoader.sFastKeyCache`, and lazy `MusicBackdropView` scratch buffers.
- **Zero-Allocation 60fps Lyrics Renderer:** Cached `FontChoice.faceEpoch()`, `Cell.blank`, and special `LineBlock` instances in `RubyLyricsView` to eliminate per-frame churn during smooth karaoke playback.
- **Instant Single-Track Prefetch:** Added a 2-second debounced transient RAM prefetch in `DockMusicPill` for the currently playing track only (no disk cache, no bulk scraping).
- **Verification:** Added `Fix145OptimizeCheck` (27/27 default ART suites passing).

## [3.3-fix.144] - 2026-11-22

### Lyric Matching Accuracy
- Added Japanese corner-quote title extraction (`「...」`, `『...』`), `Artist - Title` normalization, and upload/MV suffix stripping in `LyricMatch`.
- Introduced multi-factor `Lyrics.quality` scoring and improved best-candidate selection in `AggregateLyrics`.
- Added TV-size cut rejection (`isTruncatedForDuration`) and two-tier conditional `±10 s` duration tolerance for music videos.
- **Verification:** Added `Fix144AccuracyCheck` and `LiveParallelLyricsCheck`.

## [3.3-fix.143] - 2026-11-22

### Visuals
- Added 60fps VSync-driven, zero-permission Liquid Glass `MusicVisualizerView` (`MODE_DOCK` 4 backlit capsules and `MODE_STAGE` dual-layer silk aura ribbon with 28 symmetric floating glass capsules).
- **Verification:** Added `Fix143VisualizerCheck`.

## [3.3-fix.142] - 2026-11-21

### Improvements
- Refined media metadata normalization, lyric source prioritization, and popup/dock state synchronization (`Fix142Check`).

## [3.3-fix.141] - 2026-11-21

### Security & Stability
- Hardened lyric URL validation, path-traversal guards, and XXE-resistant XML parsing for TTML/QRC providers (`Fix141Check`).

## [3.3-fix.140] - 2026-11-21

### Lyrics & Media
- Expanded parallel multi-source lyric lookup and BitChord/direct `MediaBrowserService` discovery (`Fix140LyricsCheck`, `BitChordLyricsCheck`).
