# PSneo TAS
Giả lập PS1 cho Android (arm64, Android 11+) dành cho làm TAS. Core: [Beetle PSX](https://github.com/libretro/beetle-psx-libretro) (GPLv2), tải lúc build.

## Cài
Mỗi lần code được đẩy lên nhánh `main`, GitHub Actions build APK và đăng ở mục **Releases**.

## Dùng
- Cần BIOS PS1 (512 KB) và game `.cue`+`.bin`, `.chd` hoặc `.pbp` tự dump.
- Save/Load: 6 slot có ảnh xem trước.
- −1 / +1 Frame: chỉ khi Pause.
- Hold: khi Pause, bấm đúp nút hoặc hướng để giữ / thả.
- Rec: ghi input theo numpad notation. Video: Normal (hình + tiếng) hoặc Frames (MP4 có tiếng, GIF không tiếng).
- Video xuất ra nằm ở `Movies/PSneoTAS/`.

## Giới hạn hiện tại
- Memory card không được lưu lại sau khi đóng app, hãy dùng save slot.
- Chưa hỗ trợ game nhiều đĩa và analog.
- Cập nhật core có thể làm save slot cũ không nạp được.
