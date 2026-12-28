<div align="center">

# Liquid Launcher

**Giao diện kính mờ Clear Glass không viền, bộ xử lý Rust + ARM NEON SIMD JNI, trung tâm truyền tệp/sao lưu Wi-Fi QR và sân khấu nhạc 60fps cho Android TV — gọn dưới 1.8 MiB.**

[![CI Build & Security Audit](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml)
[![Lyric Providers Health](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml)
[![Version](https://img.shields.io/badge/release-v3.3--fix.191-0ea5e9?style=flat-square)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Download APK](https://img.shields.io/badge/Tải_APK-Android_TV-2563eb?style=flat-square&logo=android&logoColor=white)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Android API](https://img.shields.io/badge/Android_TV-API_26%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#yêu-cầu-môi-trường)
[![Rust](https://img.shields.io/badge/Rust-1.85.1_NEON_(JNI)-f97316?style=flat-square&logo=rust&logoColor=white)](#kiến-trúc-hệ-thống)
[![Page Size](https://img.shields.io/badge/ELF_Alignment-16_KB-6366f1?style=flat-square)](#tính-năng-nổi-bật)
[![License: MIT](https://img.shields.io/badge/License-MIT-22c55e?style=flat-square)](LICENSE)
[![Security](https://img.shields.io/badge/Security-Policy-10b981?style=flat-square)](SECURITY.md)

[English](README.md) · **Tiếng Việt**

[Hình ảnh](#hình-ảnh-giao-diện) · [Tính năng](#tính-năng-nổi-bật) · [Kiến trúc](#kiến-trúc-hệ-thống) · [Hiệu năng](#tối-ưu-hiệu-năng--ram) · [Biên dịch](#hướng-dẫn-biên-dịch-nhanh) · [Kiểm thử & CI](#kiểm-thử--xác-minh-trên-thiết-bị) · [Bảo mật](#bảo-mật--quyền-riêng-tư)

</div>

---

## Tổng quan

**Liquid Launcher** là lớp mở rộng giao diện cho launcher Android TV, tối ưu cho ngôn ngữ **kính mờ trong sáng Clear Glass không viền**, **thao tác remote D-pad trực quan**, **TV cấu hình RAM thấp (1.5–2 GB)** và **độ mượt 60fps**. Dự án gồm **102 lớp Java overlay**, **5 tệp mã nguồn Rust + C11 ARM NEON SIMD không phụ thuộc crate ngoài**, **28 stub API máy chủ** và **86 lớp kiểm thử** (**25** bộ host test thuần JVM + **59** bộ ART ngoại tuyến mặc định + **1** bộ kiểm thử lời trực tuyến tùy chọn).

Từ `v3.3-fix.171`, cầu nối ADB rời, từ điển Kuromoji và gói âm thanh UI/WAV đã được gỡ bỏ—rút dung lượng APK ký sẵn từ `15.4 MB` xuống còn **`1.75 MiB` (`-88.1%`)**, đồng thời đưa RAM nền thực tế trên TV Android 10 Mali 1.8 GB xuống mức **`42–69 MiB` PSS** (`Java Heap ~2.7 MiB`, `Skia GPU 9.9 MiB`, `p50 = 5 ms`).

> **Tải APK & Phạm vi kho mã nguồn:** Tệp APK cài sẵn (kèm `SHA256SUMS.txt` để đối chiếu) được phát hành riêng tại mục **[GitHub Releases](https://github.com/Zewieee/liquid-launcher/releases/latest)**. Kho Git này giữ **100% thuần mã nguồn gốc** (`src/`, `native/`, `stubs/`, `stubs-extra/`, `validation/` và công cụ build/bảo trì)—tuyệt đối không đưa tệp `.apk`/`.jar`, thư mục `work/`, keystore ký số hay `.env` lên nhánh Git. Xem thêm [SECURITY.md](SECURITY.md).

---

## Hình ảnh giao diện

<div align="center">

### Màn hình chính Clear Glass & Thanh Dock trên cùng (Visualizer 4 cột `MODE_DOCK`)
![Liquid Launcher Home & Top Dock](docs/screenshots/home.jpg)

### Sân khấu Popup Nhạc 60fps
![Liquid Launcher Music Stage Popup](docs/screenshots/music-stage.jpg)
*Ghi chú: Ảnh chụp từ bản v3.3 trước đó; từ `v3.3-fix.178`–`fix.185`, sân khấu nhạc đã gọn lại thành thẻ nổi `816×458dp` với bìa vuông sạch không nút đè, cụm điều khiển tối giản kiểu Apple Music (tiêu đề + nghệ sĩ 1 dòng, thanh pill full-width, nút nổi không viền), 2 chế độ (`Kính mờ` / `Đĩa than`), cố định chữ trắng và lời 1 kiểu chữ gốc đồng nhất có bokeh Depth-of-Field ARM NEON.*

### Trung tâm điều khiển Clear Glass (Làm mờ nền trực tiếp bằng Rust/NEON JNI)
![Liquid Launcher Control Center](docs/screenshots/control-center.jpg)
*Ghi chú: Từ `v3.3-fix.187`, kính mờ Trung tâm điều khiển đã được làm sáng trong hơn, bỏ phần âm thanh/kính dock thừa và rút gọn Cài đặt thành lưới bento 4 trên 3.*

</div>

---

## Tính năng nổi bật

### 1. Giao diện Clear Glass sáng trong, Trung tâm điều khiển & Video nền HWC Direct
- **Vật liệu Clear Glass đồng nhất (`GlassPolicy`, `SingleMode`, `AppFocusGlass`, `DockGlass`, `WallpaperTheme`, `HomeDepthMotion`):** Kính mờ trong sáng không viền xuyên suốt Home, Đồng hồ, Thư mục, Hộp thoại và Trung tâm điều khiển, tự phối màu theo hình nền kèm đổ bóng chữ mềm `ClearGlass.shadow`; loại bỏ hẳn lớp kính dock cũ và nhánh thấu kính khúc xạ (`0 MB`).
- **Chặn nhân đôi `MainActivity` trên Android 10 (`HomeInstanceGuard`):** Giữ `singleTask` để không làm gãy `startActivityForResult`, đồng thời chuyển hướng mọi bản sao ở stack thường về duy nhất `StackId=0 (home)` (`Activities: 1`, `ViewRootImpl: 1`).
- **Video hình nền trực tiếp HWC `DEVICE` không rớt khung (`WallpaperDirect`, `WallpaperRenderer`, `WallpaperVideo`, `LiveWallpaper`):** Phát MP4 ổn định trực tiếp trên `SurfaceView` nền dưới (`0` khung rớt / `60.0 fps`), ngủ đông `EGLContext` của lớp chuyển cảnh GL (`WallpaperRenderer.hibernate()`), giữ decoder `15 giây` khi chuyển app để về Home chạy tiếp không nhảy khung, hỗ trợ xoay `90°`/`270°` và bảo vệ VDEC 4K.
- **Bộ sưu tập hình nền & chuyển động mượt (`AvantGardePickers`, `WallpaperCollectionHelper`, `WallpaperMedia`, `WallpaperIntegrity`, `WallpaperTransitionCrop`, `PopupOptimizer`):**
  - 2 kiểu chọn gốc: **`Lát cắt` (`Slices`)** và **`Ma trận` (`Matrix`)**.
  - 6 hiệu ứng chuyển cảnh mượt (`random`, `fade`, `cinematic-drift`, `glass-sweep`, `soft-aperture`, `aurora-silk`).
  - Chặn trùng lặp theo nội dung byte trên cả `personal-*` lẫn `wp-*` khi quét và nhập mới; mở khóa giữ `OK` xóa toàn bộ hình nền/video trong thư mục riêng launcher trong khi bảo vệ tuyệt đối ảnh gốc ở `/sdcard/Pictures`, `/sdcard/Download`, USB.
  - Tinh chỉnh đường cong `PathInterpolator` chậm mượt hơn trên toàn bộ hộp thoại, Control Center, tile Home, dock và Music Player, kèm **Đồng hồ chờ Ambient** (`CrystalSoundEngine`).
- **Trung tâm điều khiển 3 cột, Thư mục & Thông tin thiết bị (`ReferenceControlPanel`, `ControlPanelHelper`, `AdjustmentMode`, `DeviceInfoDialog`, `DeviceInfoReader`, `AvatarStore`, `FolderUi`, `AppSearch`, `DockStats`, `FontChoice`, `FontImport`):**
  - Lối tắt Mạng, hộp thoại **Thông tin thiết bị**, ô xem trước Hình nền, Đồng hồ/Ngày kèm **Ảnh đại diện**, vòng D-pad **Đèn nền / Âm lượng / Hình ảnh**, Ngõ vào TV, Dọn RAM, Cài đặt TV, Thư mục/Tìm kiếm/Thông số ngoài luồng UI và phông chữ `.ttf`/`.otf` nhập ngoài.

### 2. Động cơ Rust + C11 ARM NEON SIMD không phụ thuộc crate (`native/`)
- **Các kernel khóa thẳng pixel (`lib.rs`, `backdrop.rs`, `pixels.rs`, `video.rs`, `pixels_jni.c`):**
  - **Làm mờ nền Music Player (`blurBackdropNative`)** & **Bokeh trường ảnh lời bài hát (`blurAlphaNative`)**: ARM NEON SIMD chạy thẳng trên bộ nhớ `AndroidBitmap_lockPixels` (`0 byte` mảng `int[]` Java, `1.68 ms` Kính mờ / `3.37 ms` Đĩa than — nhanh gấp `7.4×`).
  - **18 hiệu ứng ảnh `PhotoFx` (`photoFxNative`)**: vector hóa `float32x4_t` kèm Newton-Raphson `vrsqrteq_f32` (nhanh gấp `8.3×`, triệt tiêu đỉnh `16.6–66.3 MB` Java Heap ở ảnh 1080p/4K).
  - **Gộp nhận diện nền icon BFS + phối màu (`transformBitmapNative` / `recolourNative`)**: chuyển histogram 4096 ô, ray-march và BFS xuống bộ đệm native tái sử dụng (`~653 KB` Java Heap giảm cho mỗi icon `256×256`).
  - **Gộp làm mờ + tối nền popup (`blurAndDimNative`, `9.4×`)** & **Làm nét 3 dòng xoay vòng NEON (`sharpenNative`, `5.6×`, khớp bit 100% với `-ffp-contract=off`)**.
  - **Vẽ chuyển cảnh video GLESv2 (`drawNative`)** và xả bộ đệm nháp native tường minh (`trimNative -> lp_trim()`).
- **Biên dịch tăng cường bảo mật 16 KB ELF:** Hỗ trợ `armeabi-v7a` và `arm64-v8a` với `-Wall -Wextra -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 -fvisibility=hidden -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -Wl,-z,relro,-z,now,-z,noexecstack` và kiểm duyệt danh sách `NEEDED` bằng `llvm-readelf`.

### 3. Chuyển tệp Wi-Fi QR từ điện thoại, Sao lưu JSON & Dọn RAM thông minh
- **Trung tâm Chuyển tệp Wi-Fi QR (`QrMatrixEncoder`, `LanCompanionProtocol`, `LanCompanionServer`, `LanTransferDialog`):**
  - Bộ sinh mã **QR ISO/IEC 18004 viết thuần Java** mở ngay trong Cài đặt.
  - Máy chủ HTTP/1.1 LAN tạm thời (`ServerSocket(0)` chỉ mở đúng lúc hộp thoại hiển thị, gắn thẳng IP mạng LAN), chặn IP ngoài RFC1918, chống DNS Rebinding qua header `Host`, chặn CSRF trình duyệt (`Origin`/`Sec-Fetch-Site`), token 64-bit theo phiên so sánh thời gian hằng số, tối đa 3 luồng, kiểm magic bytes và ghi đĩa trực tiếp từng khối `64 KB` (`JPG`/`PNG`/`WEBP` ≤ `35 MB`, `MP4` ≤ `200 MB`, `.ttf`/`.otf` ≤ `20 MB`, JSON ≤ `1 MB`).
- **Sao lưu & Khôi phục cấu hình JSON (`LauncherBackupManager`, `LauncherBackupPolicy`):**
  - Xuất/nhập danh sách kho `SharedPreferences` cho phép giữ nguyên kiểu dữ liệu Android, cùng `app_folders.json` và `order.txt`, chặn tuyệt đối kho/khóa bí mật và đường dẫn sandbox.
- **Dọn RAM thông minh giữ app nhạc (`RamCleaner`, `RamCleanerPolicy`):**
  - Dùng `KILL_BACKGROUND_PROCESSES` + `MemoryTrimmer`, bảo vệ ứng dụng nhạc đang phát/tạm dừng (`activeDirectPackageAndLabel()`), launcher, IME đang dùng và các dịch vụ lõi của TV.

### 4. Nhận diện nhạc trực tiếp không cần cầu nối ADB
1. **Đọc `MediaSessionManager` & đăng ký listener idempotent (`SystemMediaSessions`):** Tự ghi idempotent `GuardRevival` vào `enabled_notification_listeners` (không sinh tiến trình nền trên TV `low_ram`) để các app AndroidX Media3 1.11+ (như BitChord TV v1.11+) cho phép kết nối trực tiếp mà không cần ADB bridge.
2. **Kết nối `Media3` & `MediaBrowserService` không kích hoạt ngầm (`SpotifyMetadata.DirectHub`, `Media3SessionClient`, `GenericMediaBrowser`, `MochyMediaBrowser`):**
   - Dùng `bindFlags == 0` (không tự mở app đang đóng), xác thực `Binder.getCallingUid()`, giới hạn `Parcel ≤ 512 KB`, chia sẻ kết nối qua khoảng đệm `750 ms` giữa Dock và Popup, tự xóa cooldown tạm khi người dùng về Home hoặc mở Popup.
3. **Broadcast nhạc công khai (`PublicMusicBroadcasts`):** Bộ thu động không cần quyền, lọc đúng gói ứng dụng nhạc thực và điều khiển qua `AudioManager.dispatchMediaKeyEvent`.

### 5. Sân khấu nhạc 60fps tối giản & Lời bài hát Bokeh đồng nhất
- **Thẻ nổi gọn `816×458dp` (`MiniPlayer`, `MusicBackdropView`, `MusicStageEngine`, `MusicStageEffectView`):**
  - Ảnh bìa vuông bo góc sạch không vật cản, hàng tiêu đề + nghệ sĩ 1 dòng thẳng mép, thanh tiến trình pill full-width kèm mốc giờ phía dưới, cụm nút nổi bo tròn không viền (`◀◀ ▶ ▶▶`) và dải tiện ích gọn (`Nguồn · Kính mờ/Đĩa than · Mở app`).
  - **2 chế độ (`Kính mờ` & `Đĩa than`)**: nền blur giữ sáng 1:1 bằng ARM NEON (`ATMO_ZERO_DARKENING = true`), Đĩa than căn giữa đồng bộ trục dọc với khối bìa (tự về `0%` CPU khi tạm dừng).
  - Cố định chữ trắng tương phản cao kèm bóng mềm, bỏ sạch chữ trạng thái thừa và giữ Visualizer 60fps không cần quyền micro (`MODE_DOCK` 4 cột / `MODE_STAGE` 28 cột).
- **Tìm lời song song 6 nguồn & hiển thị 1 kiểu chữ gốc (`LiveLyrics`, `ExtraLyricSources`, `LyricSources`, `AggregateLyrics`, `ProviderLyrics`, `AppLiveLyrics`, `RubyLyricsView`):**
  - **Nguồn công khai không khóa:** **LRCLIB**, **Better Lyrics TTML** (`lyrics-api.boidu.dev`), **LrcRed / BiniLyrics TTML**, **Unison** (nghỉ 15 phút khi 404), **KuGou Direct** (hỗ trợ `[offset:±ms]`), **YouTube Music Lyrics** (khi có `youtubeId` hợp lệ), kèm nhánh tách tên song ngữ `"JP - EN"` và **App Live Lyrics** (xếp tối đa 5 dòng lịch sử mờ dần).
  - **Hiển thị 1 kiểu đồng nhất:** TTML, LRC, Plain và App Live dùng chung sân khấu chữ gốc sáng nguyên dòng + bokeh quang học 1-pass ARM NEON (`0` `SkBlurMaskFilter`, `0 KB` từ điển Kuromoji), giữ nguyên lời `Plain` đầy đủ sau khi tải xong.

---

## Kiến trúc hệ thống

```mermaid
flowchart LR
    subgraph TV["Android TV Home Overlay (Java · 102 mô-đun)"]
        UI["Clear Glass Home, Dock & Control Center\n(HomeInstanceGuard · Folders · AppSearch · DockStats · RamCleaner)"]
        WALL["Hình nền & Video HWC Direct\n(WallpaperLoads · WallpaperDirect · AvantGardePickers · WallpaperIntegrity)"]
        LAN["Wi-Fi QR & Sao lưu\n(QrMatrixEncoder · LanCompanionServer · LauncherBackupManager)"]
        STAGE["Sân khấu Nhạc 60fps & Lời Bokeh\n(MiniPlayer · MusicBackdropView · MusicStageEffectView · RubyLyricsView)"]
        HUB["Điều phối Media không ADB, Lời & RAM\n(DirectHub · Media3SessionClient · LiveLyrics · MemoryTrimmer)"]
    end

    subgraph NATIVE["Rust + C11 ARM NEON JNI (libliquid_blur.so · 16 KB ELF)"]
        BLUR["NEON Blur nền, Bokeh chữ, Dim, Sharpen & PhotoFx (backdrop.rs · pixels_jni.c)"]
        PIX["Nhận diện nền Icon BFS & Phối màu (pixels.rs)"]
        VID["Chuyển cảnh Video GLESv2 (video.rs)"]
    end

    subgraph INPUTS["API hệ thống, LAN & Nguồn công khai"]
        MEDIA["Media API công khai không cần ADB\n(Media3 · MediaBrowserService · SystemMediaSessions · Broadcasts)"]
        LYR["6 nguồn lời HTTPS không khóa\n(Song song 2 đợt · Allowlist tên miền)"]
        PHONE["Trình duyệt điện thoại LAN\n(RFC1918 tạm thời + Token 64-bit + Chống CSRF)"]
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

## Tối ưu hiệu năng & RAM

Đo trực tiếp trên **TV Android 10 Mali 1.8 GB (`armeabi-v7a`)** bản `v3.3-fix.191`:

| Thành phần | Cơ chế thực hiện | Hiệu quả đo được |
| :--- | :--- | :--- |
| **Park ảnh nền khi ra nền (`fix.191`)** | `WallpaperLoads.parkForBackground` đổi ảnh 1080p sang đệm `480×270` `RGB_565` (`259 KB`) sau `1.5 s` ẩn Home (hoặc ngay ở `level >= 60`), `recycle()` bản 1080p và nạp lại liền mạch khi về Home (`0` chớp đen) | `Skia Image Texture` **`-50.5%`** (`15.66 → 7.75 MiB`), `Native Alloc` **`-27%`** (`23.4 → 17.0 MiB`) |
| **Bitmap `HARDWARE` & `ImageCache` (`fix.191`)** | Nâng ảnh nền tĩnh Home lên `Bitmap.Config.HARDWARE` (kèm chốt copy software an toàn khi lấy màu/GL/avatar) và siết `ImageCache` (`320×180`, `192px`, `2 MiB`) | PSS nền **`42–69 MiB`**, `Java Heap ~2.7 MiB`, `Total GPU Cache 9.92 MiB` |
| **Kernel ARM NEON SIMD (`fix.175–178`)** | Khóa thẳng pixel bằng Rust + C11 NEON cho blur nền, bokeh chữ, 18 hiệu ứng `PhotoFx`, BFS icon, `blurAndDim` và `sharpen` | Blur Kính mờ `1.68 ms` / Đĩa than `3.37 ms` (`7.4×`), `PhotoFx` `8.3×`, `blurAndDim` `9.4×`, `sharpen` `5.6×`, `0 B` rác `int[]` Java |
| **Video HWC `DEVICE` & Ngủ đông EGL (`fix.163–174`)** | Phát MP4 qua `SurfaceView` HWC `DEVICE`, hủy `EGLContext` khi đang phát; gỡ sạch `SkBlurMaskFilter` mỗi khung trên `RubyLyricsView` | `0` khung rớt / `60.0 fps`, `doFrame` P50 `1.45 ms`, `gfxinfo` p50 `5 ms` |
| **Chống đẻ 2 `MainActivity` & Gỡ Bridge/Kuromoji (`fix.171–177`)** | `HomeInstanceGuard` khóa duy nhất stack Home; gỡ cầu nối ADB, Kuromoji và bộ WAV âm thanh | APK còn **`1.75 MiB` (`-88.1%`)**, `Activities: 1`, `ViewRootImpl: 1`, `0` cảnh báo hidden-API |

---

## Bảo mật & Quyền riêng tư

Xem đầy đủ mô hình mối đe dọa và quyền hệ thống tại [SECURITY.md](SECURITY.md):

- **Không có thông tin nhạy cảm trong repo:** Không lưu keystore, mật khẩu, token, cookie, API key, đường dẫn cá nhân hay IP mạng nội bộ; `build.ps1` truyền mật khẩu ký qua biến môi trường `apksigner env:`.
- **Không dùng cầu nối ADB & siết IPC:** Chỉ đọc nhạc qua API Android công khai (`Media3`, `MediaBrowserService`, `SystemMediaSessions`, `PublicMusicBroadcasts`), kiểm tra `Binder.getCallingUid()`, chặn `Parcel > 512 KB` và lọc gói phát nhạc thực.
- **Chống Confused Deputy & đọc lén sandbox (`IntentSecurity`, `WallpaperMedia`):** Kiểm duyệt `market://launch` và phím tắt; kiểm tra tệp nhập ngoài bằng `Os.fstat(S_ISREG)` + `Os.readlink("/proc/self/fd/...")` chống symlink/TOCTOU; chỉ cho phép xóa hình nền thuộc thư mục riêng `files/wallpapers/`.
- **Máy chủ LAN QR & Sao lưu cứng hóa:** Chỉ mở trên IP LAN khi hộp thoại hiển thị, chặn IP ngoài RFC1918, chống DNS Rebinding (`Host`) và CSRF (`Origin`/`Sec-Fetch-Site`), token 64-bit theo phiên, kiểm magic bytes và loại trừ hoàn toàn khóa bí mật/đường dẫn sandbox.
- **HTTPS Allowlist & chống XXE:** `LiveLyrics.allowedHost` giới hạn đúng 6 tên miền HTTPS; parser TTML/QRC chặn `DOCTYPE` và XXE.
- **Chuỗi cung ứng & Native:** Xác minh SHA-256 `snakeyaml-2.7.jar` trong [`libs/checksums.json`](libs/checksums.json); thư viện native biên dịch kèm stack canary, `_FORTIFY_SOURCE=2`, Full RELRO, NX stack và căn trang 16 KB.

---

## Yêu cầu môi trường

- **JDK 17** (`javac`, `jar`, `java`; biên dịch về `-source 8 -target 8`)
- **Android SDK** (`platform-tools`, `build-tools 35.0.0`, `platforms/android-35`)
- **Android NDK `27.2.12479018`** + **Rust `1.85.1`** (`armv7-linux-androideabi`, `aarch64-linux-android`)
- **Python 3.8+**
- *(Tùy chọn, chỉ khi đóng gói APK đầy đủ)* `apktool.jar`, thư mục `work/` giải mã từ APK gốc của riêng bạn và tệp `.keystore` lưu **ngoài** kho mã nguồn.

---

## Hướng dẫn biên dịch nhanh

```powershell
# 1. Tải & xác minh SHA-256 thư viện SnakeYAML
.\scripts\fetch-libs.ps1

# 2. Tạo cấu hình cục bộ (.env đã nằm trong .gitignore)
Copy-Item .env.example .env

# 3. Biên dịch mã nguồn overlay (Java + Rust/NEON JNI + D8 DEX, không cần work/ hay keystore)
.\build.ps1 -CompileOnly

# Bỏ qua bước build Rust nếu mã native không đổi:
.\build.ps1 -CompileOnly -SkipNative

# Hoặc đóng gói & ký APK đầy đủ:
.\build.ps1 -OutApk dist\LiquidLauncher.apk
```

---

## Kiểm thử & Xác minh trên thiết bị

Dự án đi kèm **25 bộ host test thuần JVM** (chạy ngay trên máy tính không cần TV) và **59 bộ ART ngoại tuyến mặc định** chạy trực tiếp trên Android TV (tự dọn `/data/local/tmp` sau khi xong):

```powershell
# 1. Quét vệ sinh & bảo mật ngoại tuyến (0 rò rỉ, 0 tệp nhị phân cấm)
python scripts/check-maintenance.py --offline

# 2. Biên dịch overlay
.\build.ps1 -CompileOnly -SkipNative

# 3. Chạy đủ 25 bộ host test thuần JVM (không cần TV)
.\validation\run-checks.ps1 -HostOnly

# 4. Chạy đủ 25 bộ host test + 59 bộ ART ngoại tuyến trên Android TV
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555

# Tùy chọn: kiểm tra trực tuyến các nguồn lời song song
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555 -LiveLyrics
```

### Tự động hóa CI & Giám sát nguồn lời

- **CI Build & Quét bảo mật ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)):** Chạy trên mỗi push và Pull Request để kiểm tra rò rỉ bí mật/tệp nhị phân (`scripts/check-maintenance.py --offline`), xác minh SHA-256 thư viện Maven, biên dịch **102** lớp Java overlay + **86** lớp kiểm thử với Android API 35, chạy trực tiếp toàn bộ **25** bộ host test thuần JVM, đóng gói D8 DEX và chạy `cargo check --locked` trên Rust `1.85.1`.
- **Giám sát nguồn lời hàng tuần ([`.github/workflows/provider-health.yml`](.github/workflows/provider-health.yml)):** Kiểm tra tình trạng và độ trễ các API lời bài hát HTTPS vào mỗi thứ Hai (và chạy thủ công qua `workflow_dispatch`), hoặc chạy tại máy:
  ```powershell
  python scripts/check-maintenance.py
  ```

---

## Đóng góp & Giấy phép

Mọi đóng góp, báo lỗi và đề xuất tối ưu đều được hoan nghênh! Vui lòng đọc [CONTRIBUTING.md](CONTRIBUTING.md) và [SECURITY.md](SECURITY.md) trước khi gửi Pull Request.

Phát hành theo giấy phép **MIT License** — xem chi tiết trong [LICENSE](LICENSE).
