# Custom Scheduled Messages (Morphe Patch)

Dự án Morphe Patch độc lập chạy song song với `sysadmindoc/hushmessenger` trên cùng 1 APK Facebook Messenger (`com.facebook.orca`) mà không bị xung đột class, manifest, resource hay menu.

## Đã giữ nguyên 100% từ HushMessenger
- Luồng hẹn giờ & gửi nền: `SOONEST_MS = 60_000L`, `LATE_MS = 60 * 60_000L`, `WAIT_NS = 8s`, `MAX_LENGTH = 2000`, `firstPick()` (+1h làm tròn 5 phút).
- Không lưu lịch sử đã gửi: xóa & `commit()` trước khi gửi để tránh gửi lặp.
- BroadcastReceiver: `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, fallback `armInProcess`, tách tài khoản theo `currentUser`.
- Đọc/ghi JSON chuyển sang `ioExecutor` nền kèm cache bộ nhớ để mượt với 500 tin chờ.

## 6 nâng cấp đã tích hợp
1. `MAX_WAITING = 500` (tăng từ 50).
2. Nút riêng trong Tab Menu Messenger (`ROW_ID = 0x43530002`), nằm cạnh HushMessenger.
3. Giao diện tối (Dark Mode) đồng bộ cho danh sách, dialog tạo/sửa, chọn người nhận, `DatePickerDialog` và `TimePickerDialog`.
4. Nút **Sửa** (`Edit`) bên cạnh `Cancel` / `Remove` — mở lại `SettingsDialog` kèm sẵn nội dung & giờ cũ, lưu cập nhật và đặt lại báo thức.
5. Avatar cục bộ từ cache/DB (kèm ảnh mặc định theo chữ cái đầu) và ưu tiên biệt danh (`nickname` / `custom_name`).
6. Chọn nhiều người/nhóm (chỉ khi mở từ Tab Menu) + `TimePickerDialog` chế độ đồng hồ tròn với 2 nút Ngày & Giờ trên cùng 1 hàng.

## Cách build `.mpp` bằng GitHub Actions & thêm vào Morphe Manager
1. Tạo repository mới trên GitHub và push toàn bộ thư mục này lên nhánh `main` (không cần copy thủ công `gradlew`, workflow đã tự cài Gradle 8.11.1).
2. Vào **Actions → Build and Release Morphe Patch (.mpp) → Run workflow** (hoặc đẩy tag `git tag v1.0.0 && git push --tags`).
3. Chờ workflow chạy xong, mục **Releases** sẽ tự tạo bản phát hành chứa `custom-scheduled-patches.mpp` và `patches-list.json`.
4. Mở **Morphe Manager → Settings → Patch Sources → Add source**, dán URL GitHub repo của bạn (dạng `https://github.com/<user>/<repo>`).
5. Trong **HushMessenger**, tắt công tắc **Scheduled messages** để tránh hai tính năng trùng nhau, sau đó tích chọn cả 2 nguồn khi patch APK Messenger.
