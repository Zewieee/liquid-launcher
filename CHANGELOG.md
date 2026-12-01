# Changelog

All notable changes to the **Liquid Launcher** overlay are documented in this file.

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
