# Custom Scheduled Messages (Morphe Patch)

Dự án Morphe Patch độc lập chạy song song với `sysadmindoc/hushmessenger` trên cùng 1 APK Facebook Messenger (`com.facebook.orca` và **các bản clone Messenger Hush đổi package ID**) mà không bị xung đột class, manifest, resource hay menu.

## Đã giữ nguyên 100% từ HushMessenger
- Luồng hẹn giờ & gửi nền: `SOONEST_MS = 60_000L`, `LATE_MS = 60 * 60_000L`, `WAIT_NS = 8s`, `MAX_LENGTH = 2000`, `firstPick()` (+1h làm tròn 5 phút).
- Không lưu lịch sử đã gửi: xóa & `commit()` trước khi gửi để tránh gửi lặp.
- BroadcastReceiver: `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, fallback `armInProcess`, tách tài khoản theo `currentUser`.
- Đọc/ghi JSON chuyển sang `ioExecutor` nền kèm cache bộ nhớ để mượt với 500 tin chờ.

## 3 lối vào & khả năng tương thích bản clone Messenger Hush
1. **Nút Đồng hồ góc trên bên phải** (`CLOCK_BUTTON_TAG`): nút tròn nổi trực tiếp trên thanh tiêu đề Messenger kèm badge số tin chờ, bấm vào mở ngay màn hình lên lịch đa người nhận (bỏ qua hoàn toàn cơ chế routing menu của Messenger).
2. **Nút ở Tab Menu / Side Drawer** (`ROW_ID = 0x43530002`): quét toàn bộ field R8/Redex trên Litho, chặn tap trực tiếp + lớp bảo vệ `guardSettingsRedirect` ngăn mở nhầm Cài đặt Messenger.
3. **Nhấn giữ cuộc trò chuyện** (`ROW_ID = 0x43530001`): hỗ trợ `ArrayList`, `List`, `ImmutableList`, `Builder` và tự clone mẫu dòng menu để mở sheet lên lịch cho 1 chat.
4. **Tương thích Messenger gốc & bản clone Hush**: khai báo `compatibleWith("com.facebook.orca")` để Morphe Manager / Desktop luôn nhận diện **1 ứng dụng** thay vì **0**, đồng thời dùng `getPackageName()` động và **Fullscreen Dark Dialog** dự phòng khi chạy trên bản clone đổi tên gói.
5. Các nâng cấp giao diện: `MAX_WAITING = 500`, Dark Mode toàn phần, nút **Sửa**, avatar + biệt danh cục bộ, đồng hồ tròn & chọn nhiều người nhận.

## Cách build `.mpp` bằng GitHub Actions & thêm vào Morphe Manager
1. Tạo repository mới trên GitHub và push toàn bộ thư mục này lên nhánh `main` (không cần copy thủ công `gradlew`, workflow đã tự cài Gradle 8.11.1).
2. Vào **Actions → Build and Release Morphe Patch (.mpp) → Run workflow** (hoặc đẩy tag `git tag v1.0.0 && git push --tags`).
3. Chờ workflow chạy xong, mục **Releases** sẽ tự tạo bản phát hành chứa `custom-scheduled-patches.mpp` và `patches-list.json`.
4. Mở **Morphe Manager → Settings → Patch Sources → Add source**, dán URL GitHub repo của bạn (dạng `https://github.com/<user>/<repo>`).
5. Trong **HushMessenger**, tắt công tắc **Scheduled messages** để tránh hai tính năng trùng nhau, sau đó tích chọn nguồn patch này khi patch APK Messenger hoặc bản clone Messenger Hush.
