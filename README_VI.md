<div align="center">

# Liquid Launcher

**Giao diện kính mờ Clear Glass không viền, bộ xử lý đồ họa Rust/JNI, trung tâm truyền tệp/sao lưu qua Wi-Fi QR và sân khấu nhạc kèm lời 60fps dành cho Android TV.**

[![CI Build & Security Audit](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/ci.yml)
[![Lyric Providers Health](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml/badge.svg)](https://github.com/Zewieee/liquid-launcher/actions/workflows/provider-health.yml)
[![Version](https://img.shields.io/badge/release-v3.3--fix.161-0ea5e9?style=flat-square)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Download APK](https://img.shields.io/badge/Tải_APK-Android_TV-2563eb?style=flat-square&logo=android&logoColor=white)](https://github.com/Zewieee/liquid-launcher/releases/latest)
[![Android API](https://img.shields.io/badge/Android_TV-API_26%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#yêu-cầu-môi-trường)
[![Rust](https://img.shields.io/badge/Rust-1.85.1_(JNI)-f97316?style=flat-square&logo=rust&logoColor=white)](#kiến-trúc-hệ-thống)
[![Page Size](https://img.shields.io/badge/ELF_Alignment-16_KB-6366f1?style=flat-square)](#tính-năng-nổi-bật)
[![License: MIT](https://img.shields.io/badge/License-MIT-22c55e?style=flat-square)](LICENSE)
[![Security](https://img.shields.io/badge/Security-Policy-10b981?style=flat-square)](SECURITY.md)

[English](README.md) · **Tiếng Việt**

[Hình ảnh](#hình-ảnh-giao-diện) · [Tính năng](#tính-năng-nổi-bật) · [Kiến trúc](#kiến-trúc-hệ-thống) · [Hiệu năng](#tối-ưu-hiệu-năng--ram) · [Biên dịch](#hướng-dẫn-biên-dịch-nhanh) · [Kiểm thử & CI](#kiểm-thử--xác-minh-trên-thiết-bị) · [Bảo mật](#bảo-mật--quyền-riêng-tư)

</div>

---

## Tổng quan

**Liquid Launcher** là lớp mở rộng giao diện cho launcher Android TV, tối ưu cho ngôn ngữ **kính mờ trong suốt Clear Glass không viền**, **thao tác remote D-pad trực quan**, **TV cấu hình RAM thấp (1.5–2 GB)** và **độ mượt 60fps**. Dự án gồm **104 lớp Java overlay**, **4 tệp mã nguồn Rust + C JNI không phụ thuộc crate ngoài**, **1 cầu nối `MediaSession` ADB** (tích hợp sẵn vào APK lẫn biên dịch độc lập), **28 stub API máy chủ** và **50 lớp kiểm thử** (**4** bộ host test thuần JVM + **43** bộ ART ngoại tuyến mặc định + **2** bộ kiểm thử trực tuyến tùy chọn; đạt **8,496/8,496** kiểm tra trên TV tại `v3.3-fix.161`).

> **Tải APK & Phạm vi kho mã nguồn:** Tệp APK cài sẵn (kèm `SHA256SUMS.txt` để đối chiếu) được phát hành riêng tại mục **[GitHub Releases](https://github.com/Zewieee/liquid-launcher/releases/latest)**. Bản thân kho Git này giữ **100% thuần mã nguồn gốc** (`src/`, `native/`, `bridge/`, `stubs/`, `stubs-extra/`, `validation/` và công cụ build/bảo trì)—tuyệt đối không đưa tệp `.apk`/`.jar`, thư mục `work/`, keystore ký số hay `.env` lên nhánh Git. Xem thêm [SECURITY.md](SECURITY.md).

---

## Hình ảnh giao diện

<div align="center">

### Màn hình chính Clear Glass & Thanh Dock trên cùng (Visualizer 4 cột `MODE_DOCK`)
![Liquid Launcher Home & Top Dock](docs/screenshots/home.jpg)

### Sân khấu Popup Nhạc 60fps & Lời bài hát đồng bộ (Visualizer 28 cột `MODE_STAGE`)
![Liquid Launcher Music Stage Popup](docs/screenshots/music-stage.jpg)
*Ghi chú: Ảnh chụp từ bản v3.3 trước đó; từ `v3.3-fix.157`–`fix.161`, sân khấu nhạc đã được tối giản thành cột lời tràn cao không viền (không hiện chữ trạng thái chờ/thiếu lời), 1 hàng nút điều khiển duy nhất phía dưới, 3 chế độ hiển thị (`Kính mờ` / `Đĩa than` / `Hạt sáng`), nền blur giữ sáng 1:1 không làm tối ảnh và chữ/điều khiển tự chuyển màu đen trên nền trắng.*

### Trung tâm điều khiển Clear Glass (Làm mờ nền trực tiếp bằng Rust/JNI)
![Liquid Launcher Control Center](docs/screenshots/control-center.jpg)

</div>

---

## Tính năng nổi bật

### 1. Giao diện Clear Glass không viền, Trung tâm điều khiển & Đồ họa Rust/JNI
- **Vật liệu kính mờ Clear Glass đồng nhất (`GlassPolicy`, `SingleMode`, `AppFocusGlass`, `DockGlass`, `HomeDepthMotion`):** Phủ kính mờ trong suốt đồng bộ từ màn hình chính, Dock, Đồng hồ, Thư mục, Hộp thoại tới Trung tâm điều khiển, tự phối màu theo hình nền (`WallpaperTheme`, `WallpaperIcons`) và có tùy chọn không viền trong suốt. Nhánh thấu kính khúc xạ cũ đã được loại bỏ hoàn toàn từ `fix.150` (`0 MB` bộ đệm thấu kính).
- **Thư viện gốc Rust/JNI (`native/`):**
  - Làm mờ nền tốc độ cao kèm thu hồi bộ đệm tạm (`lib.rs`, `RustBlur`).
  - Phối màu biểu tượng ở tầng native (`pixels.rs`, `RustPixels`).
  - Vẽ khung hình nền video GLESv2 trực tiếp ở tầng native (`video.rs`, `RustVideo`).
  - Lớp cầu nối C JNI biên dịch nghiêm ngặt `-Wall -Wextra -Werror` (`pixels_jni.c`), hỗ trợ `armeabi-v7a` và `arm64-v8a` với căn chỉnh trang **16 KB** (`-Wl,-z,max-page-size=16384`) và kiểm duyệt danh sách thư viện động `NEEDED` (`libc.so`, `libdl.so`, `libm.so`, `liblog.so`, `libjnigraphics.so`, `libGLESv2.so`).
- **Tổ chức màn hình chính & Thông số hệ thống:**
  - **Thư mục ứng dụng** (`FolderUi`, `FolderStore`, `FolderOrder`, `FolderTiles`) ghi đĩa ngoài luồng UI, danh sách **Ứng dụng gần đây** (`RecentApps`) và **Gỡ cài đặt nhanh** (`UninstallAction`).
  - **Tìm kiếm ứng dụng** không chặn UI (`AppSearch`, `SearchMatcher`) và **Thông số CPU/RAM trực tiếp trên Dock** (`DockStats`, chu kỳ 3 giây CPU / 5 giây RAM trên luồng tự ngủ).
  - **Phông chữ tùy chỉnh** (`FontChoice`, `FontImport`): 5 họ chữ có sẵn (`Mặc định`, `Sans`, `Serif`, `Mono`, `Condensed`) cùng phông `.ttf`/`.otf` nhập ngoài.
- **Trung tâm điều khiển 3 cột & Thông tin thiết bị (`ReferenceControlPanel`, `ControlPanelHelper`, `AdjustmentMode`, `DeviceInfoDialog`, `DeviceInfoReader`, `AvatarStore`):**
  - Lối tắt Mạng, hộp thoại **Thông tin thiết bị** trực tiếp (CPU, RAM, bộ nhớ, thời gian hoạt động, bảng màu đang dùng, nút Dọn RAM ngay trong hộp thoại), ô xem trước Hình nền, Đồng hồ/Ngày kèm **Ảnh đại diện** tùy chỉnh, vòng điều chỉnh trực tiếp bằng D-pad cho **Đèn nền / Âm lượng / Chế độ hình ảnh**, cùng các nút Dock, Ngõ vào TV, Dọn RAM, Cài đặt TV và Màn hình chính.
- **Thư viện hình nền & Video nền GLESv2 (`WallpaperGallery`, `WallpaperRenderer`, `WallpaperVideo`, `WallpaperThumbLoader`, `LiveWallpaper`):**
  - Hỗ trợ ảnh tĩnh và video MP4 giải mã phần cứng qua GLESv2, tự xử lý tỉ lệ video xoay `90°`/`270°`, tải ảnh thu nhỏ song song có giới hạn (`MAX_IN_FLIGHT = 2..3`) và hiệu ứng chuyển hình nền mượt.
- **Bộ âm thanh giao diện đa gói & Đồng hồ chờ Ambient (`CrystalSoundEngine`):**
  - **6 gói âm thanh tổng hợp PCM 44.1 kHz 16-bit** (`Pha lê PS5`, `Nhung Apple TV`, `Nảy Switch`, `Giọt nước Zen`, `Quang học Sci-Fi`, `Phím cơ & Kalimba`) + gói WAV **Steam Big Picture** + **Tắt**, tạo một lần vào bộ nhớ đệm ngoài luồng UI.
  - **Đồng hồ chờ Ambient** khi rảnh (mặc định `180 giây`), tự giải phóng tài nguyên gọn khi thoát.

### 2. Chuyển tệp Wi-Fi QR từ điện thoại, Sao lưu JSON & Dọn RAM thông minh
- **Trung tâm Chuyển tệp Wi-Fi QR (`QrMatrixEncoder`, `LanCompanionProtocol`, `LanCompanionServer`, `LanTransferDialog`):**
  - Bộ sinh mã **QR chuẩn ISO/IEC 18004 viết thuần Java** (phiên bản 1–6, chế độ Byte, sửa lỗi ECC-L GF(256) Reed-Solomon, chọn mask tối ưu 0–7), mở ngay trong bảng Cài đặt (`SettingsIconPanel`).
  - Khởi chạy **máy chủ HTTP/1.1 nội bộ LAN tạm thời** chỉ sống đúng lúc hộp thoại đang mở (`ServerSocket(0)`), chặn mọi IP ngoài dải LAN RFC1918, bảo vệ bằng **token ngẫu nhiên 64-bit theo phiên** so sánh thời gian hằng số, giới hạn 3 luồng xử lý, kiểm tra magic bytes đầu tệp và **ghi trực tiếp xuống đĩa theo khối 64 KB** (không giữ cả tệp lớn trên RAM).
  - Gửi hình nền ảnh (`JPG`/`PNG`/`WEBP` ≤ `35 MB`), video nền (`MP4` ≤ `200 MB`), phông chữ (`.ttf`/`.otf` ≤ `20 MB`), hoặc tải xuống/tải lên bản sao lưu JSON (`≤ 1 MB`) ngay từ trình duyệt điện thoại cùng mạng Wi-Fi—không cần đám mây, tài khoản hay app phụ.
- **Sao lưu & Khôi phục cấu hình JSON (`LauncherBackupManager`, `LauncherBackupPolicy`):**
  - Xuất và khôi phục **10 kho `SharedPreferences` nằm trong danh sách cho phép** (`launcher_settings`, `launcher_font`, `crystal_ui_sound`, `wallpaper_icon_theme`, `wallpaper_collections`, `wallpaper_rotation`, `live_wallpaper`, `liquid_music_stage`, `liquid_lyric_choices`, `liquid_lyric_offsets`) giữ nguyên kiểu dữ liệu Android (`boolean`, `int`, `long`, `float`, `String`, `StringSet`), cùng `app_folders.json` và `order.txt` (kiểm tra tiêu đề `tvhome-order 1`).
  - Tự động loại trừ tuyệt đối các kho bí mật (`lyrics_access`, `local_bridge_auto`, `spotify_access`) và mọi khóa chứa `token`, `cookie`, `secret`, `private`, `sp_dc`, `password`, `auth`, `rsa_` ở cả hai chiều xuất/nhập; tự hạ về mặc định an toàn nếu tệp phông/video cục bộ không tồn tại trên TV mới.
- **Dọn RAM thông minh giữ nguyên app nhạc (`RamCleaner`, `RamCleanerPolicy`):**
  - Tích hợp trong Trung tâm điều khiển (`Dọn RAM`) và `DeviceInfoDialog`, dùng API chuẩn `KILL_BACKGROUND_PROCESSES` kết hợp xả bộ đệm `MemoryTrimmer`.
  - Chủ động bảo vệ **ứng dụng nhạc đang phát hoặc đang tạm dừng** (nhận diện qua Dock và cầu nối MediaSession), bản thân launcher, bàn phím IME đang dùng và các dịch vụ lõi của Android TV / Google TV / Xiaomi TV; báo rõ dung lượng RAM đã giải phóng, % RAM trống, số app nền đã đóng và tên app nhạc được giữ lại.

### 3. Nhận diện nhạc 4 tầng & Cầu nối ADB cục bộ tự phục hồi sau khởi động lại
1. **Cầu nối `MediaSession` tích hợp sẵn (`SpotifyMediaBridge`, `SpotifyBridgeProvider`, `LocalBridgeAutoStart`):**
   - Đóng gói sẵn vào `classes2.dex` (và có thể build rời trong `bridge/`) để `app_process` luôn chạy đúng phiên bản cầu nối, đọc metadata `MediaSession` công khai và tải ảnh bìa từ `ALBUM_ART_URI`/`ART_URI`/`DISPLAY_ICON_URI` (bộ tải bất đồng bộ ≤ `2 MB`, cache LRU 4 mục, chặn SSRF DNS và giới hạn ≤ 2 chuyển hướng HTTPS an toàn).
   - Tích hợp máy khách ADB v1 thuần Java chỉ kết nối loopback nội bộ (`127.0.0.1:5555`, cặp khóa RSA-2048 lưu riêng trong `filesDir`). Chỉ cần bấm nút `"Bật cầu nối"` / `"Lưu tự bật"` một lần để đồng ý hộp thoại chuẩn `"Cho phép gỡ lỗi USB?"` của Android; tiến trình tách phiên an toàn bằng `trap '' HUP` + `setsid` (khắc phục lỗi `SIGHUP`), xác minh quyền `"Luôn cho phép"` (`probeAlwaysAllow()`), đánh thức Dock & Popup trong `0 ms` và tự bật lại sau khi tắt mở/khởi động lại TV mà không cần cắm máy tính.
2. **Đọc `MediaSessionManager` hệ thống trực tiếp (`SystemMediaSessions`):** Đọc trực tiếp các `MediaSession` đang hoạt động ngay trong launcher trên thiết bị TV không thuộc cấu hình low-RAM khi có quyền `NotificationListenerService`.
3. **Kết nối `Media3` & `MediaBrowserService` không kích hoạt ngầm (`SpotifyMetadata.DirectHub`, `Media3SessionClient`, `GenericMediaBrowser`, `MochyMediaBrowser`):**
   - Tự ngắt thăm dò khi cầu nối shell đã khỏe (`needsDirectFallback`), và thăm dò không gắn `BIND_AUTO_CREATE` (`bindFlags == 0`) nên tuyệt đối không tự khởi động ngầm các ứng dụng đang đóng.
   - Bắt trực tiếp các app nhạc AndroidX `MediaSessionService`/`MediaLibraryService` (như BitChord TV 1.10.1+, Metrolist, InnerTune, OuterTune, RiMusic) và `MediaBrowserService` truyền thống, chia sẻ kết nối đếm tham chiếu với khoảng chờ `750 ms` giữa Dock và Popup.
4. **Broadcast nhạc công khai (`PublicMusicBroadcasts`):** Bộ thu động không cần quyền (chỉ đăng ký khi `DirectHub` hoạt động), hỗ trợ các broadcast công khai chuẩn của Spotify/MIUI/Android/HTC/Last.fm và điều khiển qua `AudioManager.dispatchMediaKeyEvent`.

### 4. Sân khấu nhạc 60fps không viền, 3 chế độ hiển thị & Blur sáng nguyên gốc
- **Nền Blur giữ sáng 1:1 không làm tối (`MusicBackdropView`):**
  - Bộ đệm `240×135` với độ mờ nhẹ mịn (`radius=8, passes=2` cho Kính mờ/Hạt sáng; `14/2 + 7/2` cho Đĩa than) và cờ **`ATMO_ZERO_DARKENING = true`**—giữ nguyên 100% độ sáng RGB gốc của ảnh bìa sau khi làm mờ, không kẹp HSV `v`, không nén luma và không phủ màn tối cột phải hay đáy.
  - Mốc bắt đầu hòa tan `COVER_FADE_START_FRAC = 0.62f` theo đường cong C2 quintic thuần giữ nguyên `38.1%` phần bìa trái sắc nét không bị blur lấn vào trước khi tan mượt sang vùng lời.
- **3 chế độ nền sân khấu không cần quyền mic (`MusicStageEngine`, `MusicStageEffectView`):**
  - **Kính mờ (`Glass`):** Hòa tan ảnh bìa sang nền mờ gọn nhẹ (`0` chi phí vẽ lớp phủ).
  - **Đĩa than (`Vinyl`):** Toàn nền mờ kèm đĩa than xoay mượt có nhãn ảnh bìa ở tâm và cần gạt đĩa chuyển động thực (tự dừng về `0%` CPU khi tạm dừng).
  - **Hạt sáng (`Drift`):** Hòa tan ảnh bìa kèm vòng sáng thở và 36 hạt bokeh lơ lửng tránh che cột lời.
- **Tự động đổi chữ & điều khiển sang màu đen trên nền sáng/trắng (`MusicBackdropView`, `MiniPlayer`, `RubyLyricsView`, `MusicVisualizerView`):** Đo độc lập độ sáng cảm nhận Rec.709 (`LIGHT_BG_LUMA_THRESHOLD = 168f`) cho góc dưới trái HUD và cột lời phải (ước lượng ngay `0 ms` khi đổi bài + xác thực trên bitmap nền thật). Khi bài hát có bìa sáng hoặc nền trắng, toàn bộ lời bài hát, Romaji, shader quét karaoke theo từ, tiêu đề/nghệ sĩ, thanh tiến trình, nút điều khiển, nền focus và 28 cột visualizer tự chuyển sang đen đậm (`#0E1014`) kèm viền sáng mảnh.
- **Điều khiển 1 hàng gọn gàng & không rác trạng thái (`MiniPlayer`, `RubyLyricsView`):** Toàn bộ 6 nút điều khiển nằm gọn trên 1 hàng ngang D-pad phía dưới (`Bài trước · Phát/Tạm dừng · Bài sau · Nguồn ▾ · ✦ Kiểu nền · ↗ Mở app`), phần trên ảnh bìa hoàn toàn thoáng sạch (nút cầu nối tự ẩn `View.GONE` sau khi duyệt bền vững), còn cột phải dành trọn chiều cao cho lời bài hát (`bottomClear = 12dp`) và để trống sạch không vẽ chữ `"Đang tìm lời…"` / `"Chưa tải được lời bài hát"` khi chưa có lời.
- **Visualizer 60fps không cần quyền micro (`MusicVisualizerView`):** `MODE_DOCK` (4 viên kính phát sáng trên Dock) và `MODE_STAGE` (dải lụa ánh sáng 2 lớp + 28 cột kính đối xứng đổi màu theo ảnh bìa), tự dừng khi tắt nhạc hoặc rời màn hình.

### 5. Lời bài hát song song 7 nguồn thích ứng, Karaoke trung thực & Romaji dưới chữ
- **Tìm lời song song 2 đợt thích ứng (`LiveLyrics`, `ExtraLyricSources`, `LyricSources`, `AggregateLyrics`, `ProviderLyrics`, `AppLiveLyrics`):**
  - **Đợt 1 (truy vấn đồng thời 5 nguồn công khai không cần khóa API):**
    1. **LRCLIB** (`lrclib.net` — `/api/get` + `/api/search`)
    2. **Better Lyrics TTML** (`lyrics-api.boidu.dev` → `api.betterlyrics.org`)
    3. **LrcRed / BiniLyrics TTML** (`lrc.red` tra cứu ISRC → `/api/v1` → `/search.json` + `lyrics-storage.binimum.org`)
    4. **Unison** (`unison.betterlyrics.org`, tự nghỉ 15 phút sau 2 lỗi 404 liên tiếp)
    5. **LyricsPlus** (`lyricsplus.prjktla.my.id`, JSON theo âm tiết; không làm nghẽn Đợt 2)
  - **Đợt 2 (tự kích hoạt khi nhóm nhanh hụt hoặc sau `1.4 giây` chưa có lời đồng bộ):**
    6. **KuGou Direct** (`lyrics.kugou.com` tìm và tải trực tiếp)
    7. **Tab lời YouTube Music** (`music.youtube.com/youtubei/v1/next` + `browse`, không cần khóa API, chỉ chạy khi có `youtubeId` hợp lệ), kèm lượt dự phòng tìm tên Romaji trên LRCLIB cho bài tiếng Nhật.
  - **Lời trực tiếp từ ứng dụng (`AppLiveLyrics`):** Nhận trực tiếp dòng lời `DISPLAY_SUBTITLE` từ các trình phát hỗ trợ (như BitChord TV) với hiệu ứng trượt mượt.
- **Chuẩn hóa & chấm điểm 4 tầng (`LyricMatch`, `Lyrics`):** Tách tiêu đề trong ngoặc góc tiếng Nhật (`「...」`, `『...』`), lọc hậu tố MV/kênh tải lên, khử trùng lặp tiêu đề song ngữ, loại bản cắt TV-size (`isTruncatedForDuration`) và áp dụng dung sai `±10 giây` có điều kiện cho MV.
- **Karaoke trung thực & Romaji tiếng Nhật ngoại tuyến (`RubyLyricsView`, `JapaneseRomaji`):**
  - Chỉ tô chữ chạy karaoke **khi nguồn cung cấp mốc thời gian từ/đoạn thật**—không giả lập nhịp trên lời thường.
  - Bộ tách từ **Kuromoji IPADIC** ngoại tuyến (xác minh SHA-256) gắn phiên âm Romaji ngay **bên dưới** từng từ tiếng Nhật, kết hợp đổ bóng chữ tối gọn (`setShadowLayer`) giữ lời bài hát trắng sắc nét ngay cả trên nền blur sáng nguyên gốc.

---

## Kiến trúc hệ thống

```mermaid
flowchart LR
    subgraph TV["Android TV Home Overlay (Java · 104 mô-đun)"]
        UI["Clear Glass Home, Dock & Control Center\n(AppFocusGlass · Folders · AppSearch · DockStats · RamCleaner)"]
        LAN["Wi-Fi QR & Sao lưu\n(QrMatrixEncoder · LanCompanionServer · LauncherBackupManager)"]
        STAGE["Sân khấu Nhạc & Lời\n(MiniPlayer · MusicBackdropView · MusicStageEffectView · RubyLyricsView)"]
        HUB["Điều phối Media 4 tầng & Lời\n(DirectHub · LocalBridgeAutoStart · LiveLyrics · MemoryTrimmer)"]
        KURO["Kuromoji IPADIC ngoại tuyến\n(JapaneseRomaji · SHA-256)"]
    end

    subgraph NATIVE["Rust + C JNI (libliquid_blur.so · 16 KB ELF)"]
        BLUR["Blur & Thu hồi RAM (lib.rs)"]
        PIX["Phối màu Icon (pixels.rs)"]
        VID["Video nền GLESv2 (video.rs)"]
    end

    subgraph INPUTS["Nguồn hệ thống, LAN & API công khai"]
        MEDIA["Media API công khai\n(Media3 · MediaBrowserService · SystemMediaSessions · Broadcasts)"]
        ADB["Cầu nối ADB cục bộ\n(127.0.0.1:5555 · SpotifyMediaBridge tích hợp)"]
        LYR["7 nguồn lời HTTPS không khóa\n(Song song 2 đợt · Allowlist tên miền)"]
        PHONE["Trình duyệt điện thoại LAN\n(RFC1918 tạm thời + Token 64-bit)"]
    end

    MEDIA --> HUB
    ADB -. người dùng duyệt .-> HUB
    LYR --> HUB
    PHONE <--> LAN
    KURO --> STAGE
    HUB --> UI
    HUB --> STAGE
    UI --> NATIVE
    STAGE --> NATIVE
```

---

## Tối ưu hiệu năng & RAM

Được thiết kế cho phần cứng Android TV RAM 1.5–2 GB:

| Thành phần | Cơ chế thực hiện | Hiệu quả |
| :--- | :--- | :--- |
| **Media không kích hoạt ngầm & Poll O(1)** | `SpotifyMetadata.DirectHub` (`750 ms` grace), tự bỏ qua khi cầu nối khỏe, `bindFlags == 0`, và cache vòng 4 ô `RevisionSlot` theo `Bitmap.getGenerationId()` | Không đánh thức app nền đang đóng, không giật khi mở popup, `0` lệnh JNI `getPixel`/`SHA-256` khi ổn định |
| **Lời 60fps & Nền sân khấu** | Cache `FontChoice.faceEpoch()`, `Cell.blank`, mảng `cpMetrics`, `LineBlock` (`RubyLyricsView`) và bộ đệm blur tái sử dụng `240×135` (`MusicBackdropView`) | Không tạo rác bộ nhớ hay gọi `Paint.measureText` JNI mỗi khung hình; `Đĩa than` về `0%` CPU khi tạm dừng |
| **Luồng nền có giới hạn** | `ThreadPoolExecutor` tự giải phóng luồng nhàn rỗi (`allowCoreThreadTimeOut(true)`) cho lời bài hát, ảnh thu nhỏ (`MAX_IN_FLIGHT = 2..3`), DockStats, Thư mục, Âm thanh và LAN (3 luồng) | Không sinh luồng thừa mỗi lần mở hộp thoại; tự thu hồi luồng khi rảnh |
| **Xả RAM trước Popup & Đồng bộ** | `MemoryTrimmer.trimBeforePopup` + `MemoryTrimmer.trim` (`ImageCache`, `ControlPanelHelper`, `WallpaperThumbLoader`, `CrystalSoundEngine`, `AvatarStore`, `JapaneseRomaji`, `FastPixelOps`/`lp_trim`, `PopupOptimizer`, `MusicBackdropView`, `WallpaperTheme`, `LiveLyrics`, `SpotifyMetadata`, `heroArtCache`, xả scratch GPU Skia) | Giảm đỉnh RAM trước khi mở `MiniPlayer` (`ARTWORK_DECODE_CAP = 768`) và giải phóng bộ đệm Java + C/Rust ngay khi hệ thống báo thiếu RAM |
| **Truyền tệp LAN không tốn RAM** | `LanCompanionServer` ghi thẳng xuống đĩa theo khối `64 KB` | Tải video hình nền MP4 tới `200 MB` mà không giữ toàn bộ tệp trong heap JVM |
| **Tải trước đúng 1 bài** | `DockMusicPill` tải trước vào RAM tạm sau `2 giây` debounce + cơ chế nghỉ 15 phút khi `Unison` báo 404 | Mở Popup thấy lời gần như `0 ms`, không ghi đĩa, không tải hàng loạt |

---

## Bảo mật & Quyền riêng tư

Xem mô tả đầy đủ các giới hạn và quyền hệ thống tại [SECURITY.md](SECURITY.md):

- **Không chứa thông tin nhạy cảm trong repo:** Không lưu keystore, mật khẩu, token, cookie, API key, đường dẫn cá nhân hay IP mạng nội bộ; `build.ps1` truyền mật khẩu ký số qua `apksigner env:`.
- **Cầu nối ADB chỉ loopback & do người dùng chấp thuận:** `LocalBridgeAutoStart` chỉ gọi `127.0.0.1:5555` với cặp khóa RSA-2048 lưu riêng trong `filesDir`, luôn đi qua hộp thoại hệ thống `"Cho phép gỡ lỗi USB?"`.
- **Máy chủ LAN QR tạm thời & Sao lưu theo danh sách cho phép:** Chỉ mở khi hộp thoại QR hiển thị, lọc IP RFC1918, kiểm tra token 64-bit theo thời gian hằng số, kiểm tra magic bytes và chặn hoàn toàn kho/khóa chứa bí mật trong tệp sao lưu JSON.
- **HTTPS Allowlist, chặn SSRF & chống XXE:** `LiveLyrics.allowedHost` giới hạn tên miền HTTPS; bộ phân tích TTML/QRC chặn `DOCTYPE`, thực thể ngoài và giới hạn dung lượng; bộ tải ảnh bìa `ALBUM_ART_URI` lọc giao thức `https://`/`content://` và chống SSRF IP nội bộ.
- **Kiểm toàn vẹn phụ thuộc:** Xác minh SHA-256 cố định trong [`libs/checksums.json`](libs/checksums.json) trước mọi bản build và trên CI.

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
# 1. Tải & xác minh SHA-256 thư viện Kuromoji + SnakeYAML
.\scripts\fetch-libs.ps1

# 2. Tạo cấu hình cục bộ (.env đã nằm trong .gitignore)
Copy-Item .env.example .env

# 3. Biên dịch mã nguồn overlay (Java + Rust/JNI + D8 DEX, không cần work/ hay keystore)
.\build.ps1 -CompileOnly

# Bỏ qua bước build Rust nếu mã native không đổi:
.\build.ps1 -CompileOnly -SkipNative

# Hoặc đóng gói & ký APK đầy đủ:
.\build.ps1 -OutApk dist\LiquidLauncher.apk
```

### Cầu nối ADB thủ công (Tùy chọn)

Trên TV, bạn có thể bật cầu nối trực tiếp không cần PC qua nút `"Bật cầu nối"` tích hợp sẵn. Nếu muốn khởi chạy hoặc dừng thủ công qua máy tính:

```powershell
.\bridge\build.ps1
.\bridge\start-bridge.ps1 -Tv 192.168.1.100:5555
.\bridge\stop-bridge.ps1 -Tv 192.168.1.100:5555
```

---

## Kiểm thử & Xác minh trên thiết bị

Dự án đi kèm **4 bộ kiểm thử host thuần JVM** (chạy ngay trên máy tính không cần TV) và **43 bộ kiểm thử ART mặc định** chạy trực tiếp trên Android TV (tự dọn `/data/local/tmp` sau khi xong):

```powershell
# 1. Quét vệ sinh & bảo mật ngoại tuyến (0 rò rỉ, 0 tệp nhị phân cấm)
python scripts/check-maintenance.py --offline

# 2. Biên dịch overlay + cầu nối
.\build.ps1 -CompileOnly -SkipNative
.\bridge\build.ps1

# 3. Chạy 4 bộ host test thuần JVM (Fix155HostTest..Fix158HostTest, không cần TV)
.\validation\run-checks.ps1 -HostOnly

# 4. Chạy đủ 4 bộ host test + 43 bộ ART ngoại tuyến trên Android TV
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555

# Tùy chọn: kiểm tra trực tiếp MediaSession TV hoặc 7 nguồn lời trực tuyến
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555 -Live
.\validation\run-checks.ps1 -Tv 192.168.1.100:5555 -LiveLyrics
```

### Tự động hóa CI & Giám sát nguồn lời

- **CI Build & Quét bảo mật ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)):** Chạy trên mỗi push và Pull Request để kiểm tra rò rỉ bí mật/tệp nhị phân (`scripts/check-maintenance.py --offline`), xác minh SHA-256 thư viện Maven, biên dịch **104** lớp Java overlay + cầu nối + **50** lớp kiểm thử với Android API 35, chạy trực tiếp **4** bộ host test thuần JVM (`Fix155HostTest`–`Fix158HostTest`), đóng gói D8 DEX + từ điển Kuromoji và chạy `cargo check --locked` trên Rust `1.85.1`.
- **Giám sát nguồn lời hàng tuần ([`.github/workflows/provider-health.yml`](.github/workflows/provider-health.yml)):** Tự động kiểm tra tình trạng và độ trễ các API lời bài hát HTTPS vào mỗi thứ Hai (và chạy thủ công bất cứ lúc nào qua `workflow_dispatch`), hoặc chạy tại máy:
  ```powershell
  python scripts/check-maintenance.py
  ```

---

## Đóng góp & Giấy phép

Mọi đóng góp, báo lỗi và đề xuất tối ưu đều được hoan nghênh! Vui lòng đọc [CONTRIBUTING.md](CONTRIBUTING.md) và [SECURITY.md](SECURITY.md) trước khi gửi Pull Request.

Phát hành theo giấy phép **MIT License** — xem chi tiết trong [LICENSE](LICENSE).
