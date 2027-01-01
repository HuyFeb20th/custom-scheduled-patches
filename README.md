# Custom Scheduled Messages (Morphe Patch)

Dự án Morphe Patch độc lập chạy song song với `sysadmindoc/hushmessenger` trên cùng 1 APK Facebook Messenger (`com.facebook.orca` và **các bản clone Messenger Hush đổi package ID**) mà không bị xung đột class, manifest, resource hay menu.

## Đã giữ nguyên 100% từ HushMessenger
- Luồng hẹn giờ & gửi nền: `SOONEST_MS = 60_000L`, `LATE_MS = 60 * 60_000L`, `WAIT_NS = 8s`, `MAX_LENGTH = 2000`, `firstPick()` (+1h làm tròn 5 phút).
- Không lưu lịch sử đã gửi: xóa & `commit()` trước khi gửi để tránh gửi lặp.
- BroadcastReceiver: `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, fallback `armInProcess`, tách tài khoản theo `currentUser`.
- Đọc/ghi JSON chuyển sang `ioExecutor` nền kèm cache bộ nhớ để mượt với 500 tin chờ.

## 2 lối vào & khả năng tương thích bản clone Messenger Hush (đã bỏ nút góc trên)
1. **Nút ở Tab Menu / Side Drawer** (`ROW_ID = 0x43530002`): đối chiếu theo `MenuRows.java` gốc (`DrawerFolderKey` + tiêu đề 1 trường `String`), hook **toàn bộ** builder & click handler qua `classDefForEach`, quét đệ quy `AccessibilityNodeInfo` + Litho + `guardSettingsRedirect` (3s) để không mở nhầm Cài đặt Messenger.
2. **Nhấn giữ cuộc trò chuyện** (`ROW_ID = 0x43530001`): luôn hiển thị nút hẹn giờ khi mở menu nhấn giữ (không bị ẩn khi chưa khớp reply sender), hỗ trợ `ArrayList`, `List`, `ImmutableList`, `Builder`, tra cứu `ThreadSummary` độ sâu 2 và tự clone mẫu dòng kèm icon `CALENDAR`/`CLOCK`.
3. **Tương thích Messenger gốc & bản clone Hush**: khai báo `compatibleWith("com.facebook.orca")` để Morphe Manager / Desktop luôn nhận diện **1 ứng dụng** thay vì **0**, đồng thời dùng `getPackageName()` động, `onNewIntent` và **Fullscreen Dark Dialog** dự phòng khi chạy trên bản clone đổi tên gói.
4. Các nâng cấp giao diện: `MAX_WAITING = 500`, Dark Mode toàn phần, nút **Sửa**, avatar + biệt danh cục bộ, đồng hồ tròn & chọn nhiều người nhận.

## Cách build `.mpp` dùng chung cho CẢ máy tính & điện thoại
1. Tạo repository mới trên GitHub và push toàn bộ thư mục này lên nhánh `main` (workflow tự cài Gradle 8.11.1 + JDK 17).
2. Vào **Actions → Build and Release Morphe Patch (.mpp) → Run workflow** (hoặc đẩy tag `git tag v1.0.0 && git push --tags`).
3. Release tự xuất bản 3 file dùng chung cho cả PC & Android:
   - `custom-scheduled-patches.mpp` (chứa cả **JVM `.class`** cho Morphe Desktop/CLI lẫn **`classes.dex`** cho Morphe Manager Android + `patches-list.json` + `custom-scheduled.rve`)
   - `patches-list.json` (khai báo `com.facebook.orca`, hiển thị đúng **1 ứng dụng**)
   - `patches-bundle.json` (link tự động cập nhật cho nguồn GitHub)

### Cài trên điện thoại (Morphe Manager)
1. Mở **Morphe Manager → Settings → Patch Sources → Add source**, dán URL GitHub repo (`https://github.com/<user>/<repo>`) hoặc link `patches-bundle.json` trong bản Release.
2. Nếu nạp file thủ công: tải `custom-scheduled-patches.mpp` và chọn file trong mục Patch Sources.
3. Chọn APK Messenger gốc (`com.facebook.orca`), tích chọn **Custom Scheduled Messages** (và HushMessenger / patch đổi tên gói nếu muốn tạo bản clone).

### Cài trên máy tính (Morphe Desktop / Morphe CLI)
1. **Morphe Desktop GUI**: thêm URL GitHub repo (hoặc nạp file `custom-scheduled-patches.mpp`) — phần mềm sẽ hiện **Bản vá: 1**, **Ứng dụng: 1**.
2. **Morphe CLI**: chạy lệnh:
   ```bash
   java -jar morphe-desktop-all.jar patch -p custom-scheduled-patches.mpp -o messenger-patched.apk messenger-stock.apk
   ```
3. Chuyển file `messenger-patched.apk` sang điện thoại để cài (hoặc chạy `adb install -r messenger-patched.apk`).
