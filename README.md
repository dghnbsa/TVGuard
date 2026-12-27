# 🛡️ TVGuard — Ứng dụng Giám sát, Khoá & Giới hạn thời gian xem Android TV Box

Ứng dụng Kotlin nhẹ, chạy trực tiếp trên Android TV / Android Box (Android 7.0 – Android 15), điều khiển và giám sát từ xa **100% qua Telegram Bot** (không cần thuê server hay dựng web).

## Tính năng chính
- **Điều khiển trực tiếp qua Telegram Bot** với menu nút bấm trực quan (`/menu`) và đầy đủ lệnh văn bản.
- **Giám sát thời gian thực**:
  - Trạng thái Online/Offline, màn hình TV đang bật hay tắt.
  - Ứng dụng đang mở hiện tại (YouTube, Netflix, FPT Play, v.v.).
  - Thống kê tổng thời gian xem trong ngày và chi tiết thời gian dùng từng ứng dụng (`/stats`).
  - Tự động gửi thông báo về Telegram khi Box khởi động, khi sắp hết giờ (còn 10p & 5p), khi tự động khoá, hoặc khi có người cố mở Cài đặt/gỡ app.
- **Giới hạn thời gian & Lịch khung giờ**:
  - Giới hạn tổng số phút xem mỗi ngày (`/limit 120`), cộng thêm giờ nhanh (`/add 30`), đặt lại (`/reset`).
  - Thiết lập khung giờ cho phép xem theo từng thứ trong tuần (`/schedule weekday 18:00-21:00`, `/schedule weekend 08:00-11:30,14:00-21:00`).
- **Chặn riêng từng ứng dụng giải trí**:
  - Bấm 1 chạm trong `/menu` để chặn/mở **YouTube** (gồm YouTube TV, YouTube thường, YouTube Kids và SmartTube).
  - Chặn bất kỳ app nào trên Box (`/block tiktok`, `/block netflix`, `/block fptplay`, `/block vieon`, hoặc theo package từ `/apps`).
- **Khoá từ xa & Chống gỡ cài đặt**:
  - Khoá toàn màn hình kèm lời nhắn tuỳ chỉnh (`/lock Đã đến giờ đi ngủ!`), tự động tắt tiếng/dừng video đang phát.
  - Hỗ trợ mở khoá trực tiếp trên TV bằng mã PIN phụ huynh (bàn phím số điều khiển bằng remote D-pad) phòng khi mất mạng.
  - Bảo vệ chống gỡ qua **Device Admin**, chặn mở Cài đặt/Gỡ app qua **AccessibilityService**, và hỗ trợ nâng cao **Device Owner** qua ADB.
  - Hỗ trợ **gỡ quyền Device Owner / Admin sạch sẽ không cần Reset Box** qua lệnh `/allow_uninstall` hoặc nút bấm trong app (có bảo vệ PIN).

## Hướng dẫn cài đặt lên Android Box

### Bước 1: Tạo Telegram Bot
1. Mở Telegram, tìm **@BotFather** → gửi `/newbot` → đặt tên và username cho bot.
2. Copy **Bot Token** (dạng `123456789:AAH...`).

### Bước 2: Tải & Cài đặt file APK lên Android Box
Tải file `releases/TVGuard-v1.2.1.apk` trong repository này:
- **Cách 1 (USB):** Copy file `TVGuard-v1.2.1.apk` vào USB, cắm vào Android Box và cài bằng trình quản lý file.
- **Cách 2 (ADB từ máy tính):**
  ```bash
  adb connect <IP_ANDROID_BOX>:5555
  adb install -r TVGuard-v1.2.1.apk
  ```

### Bước 3: Cấu hình lần đầu trên Android Box (Quét QR bằng điện thoại — không cần gõ bằng remote!)
1. Mở ứng dụng **TVGuard** trên Android Box → trên màn hình sẽ hiện sẵn **Mã QR cấu hình nhanh**.
2. Dùng điện thoại (cùng Wi-Fi với Android Box) **quét mã QR** → trang cấu hình mở ra trên trình duyệt điện thoại → dán **Telegram Bot Token**, đặt tên Box, giới hạn phút/ngày và mã PIN → bấm **Lưu cấu hình lên Android Box**.
3. Mở Telegram trên điện thoại, nhắn `/start` cho bot vừa tạo → Bot tự động liên kết Chat ID của bạn làm Admin.
4. Cấp đủ **5 quyền hệ thống** ở cột bên phải trên màn hình TVGuard (*Hiển thị trên ứng dụng khác*, *Usage Stats*, *Trợ năng*, *Quản trị viên thiết bị*, *Bỏ qua tối ưu hoá pin*).
5. Thoát màn hình cài đặt TVGuard (máy chủ QR nội bộ sẽ tự động tắt).

### (Tuỳ chọn nâng cao) Cấp quyền qua ADB & Bật/Gỡ Device Owner
```bash
# Cấp quyền Usage Stats & Overlay
adb shell appops set com.tvguard.box GET_USAGE_STATS allow
adb shell appops set com.tvguard.box SYSTEM_ALERT_WINDOW allow

# Bật AccessibilityService
adb shell settings put secure enabled_accessibility_services com.tvguard.box/com.tvguard.box.service.GuardAccessibilityService
adb shell settings put secure accessibility_enabled 1

# (Tuỳ chọn) Bật Device Owner để chặn gỡ cài đặt tuyệt đối
# Lưu ý: Box cần tạm đăng xuất hết tài khoản Google trước khi chạy lệnh này, sau đó đăng nhập lại bình thường
adb shell dpm set-device-owner com.tvguard.box/.admin.GuardDeviceAdminReceiver
```

**Khi muốn gỡ cài đặt TVGuard (đã bật Device Owner):**
1. Gửi lệnh `/allow_uninstall` trên Telegram **hoặc** mở TVGuard trên Box → nhập mã PIN → bấm **"🔓 Gỡ quyền Admin / Device Owner (để gỡ cài đặt)"**.
2. Gỡ app bình thường trong Cài đặt Android Box hoặc chạy `adb uninstall com.tvguard.box`.

## Danh sách lệnh Telegram Bot
| Lệnh | Chức năng |
|---|---|
| `/menu` | Mở bảng điều khiển nút bấm nhanh |
| `/status` | Xem trạng thái Online, app đang mở, thời gian còn lại |
| `/stats` | Xem báo cáo tổng thời gian và top ứng dụng đã xem hôm nay |
| `/lock [tin nhắn]` | Khoá màn hình TV ngay lập tức kèm lời nhắn |
| `/unlock [số_phút]` | Mở khoá TV (mặc định mở tạm 30 phút nếu đã hết giờ/ngoài khung giờ) |
| `/timer <phút\|off>` | Hẹn giờ tự khoá sau X phút (dùng được cả khi không giới hạn ngày) |
| `/limit <phút>` | Đặt giới hạn phút xem mỗi ngày (`0` = không giới hạn) |
| `/add <phút>` | Cộng/trừ thêm phút cho hôm nay (VD: `/add 30`, `/add -15`) |
| `/reset` | Đặt lại thời gian xem hôm nay về 0 |
| `/schedule` | Xem lịch khung giờ hiện tại |
| `/schedule weekday 18:00-21:00` | Chỉ cho xem 18:00-21:00 từ Thứ 2 đến Thứ 6 |
| `/schedule weekend 08:00-11:30,14:00-21:00` | Cho xem 2 khung giờ vào Thứ 7 & Chủ nhật |
| `/schedule daily all` | Mở cả ngày không giới hạn khung giờ |
| `/schedule mon off` | Khoá cả ngày Thứ 2 |
| `/apps` | Xem danh sách app đang cài trên Box |
| `/block <tên_app\|pkg>` | Chặn riêng app (VD: `/block youtube`, `/block tiktok`, `/block netflix`) |
| `/unblock <tên_app\|all>` | Mở chặn app |
| `/blocked` | Xem danh sách app đang bị chặn |
| `/msg <nội dung>` | Hiển thị thông báo nổi trên màn hình TV |
| `/pin <4-8 số>` | Đổi mã PIN phụ huynh trên TV |
| `/protect on\|off` | Bật/tắt chặn mở Cài đặt và gỡ ứng dụng |
| `/allow_uninstall` | Gỡ quyền Device Owner / Device Admin để gỡ app TVGuard |
