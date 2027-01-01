# PSneo TAS
Giả lập PS1 cho Android (arm64, Android 11+) dành cho làm TAS. Core: [Beetle PSX](https://github.com/libretro/beetle-psx-libretro) (GPLv2), tải lúc build.

## Cài
Mỗi lần code được đẩy lên nhánh `main`, GitHub Actions build APK và đăng ở mục **Releases**.

## Dùng
- Cần BIOS PS1 (512 KB) và game `.cue`+`.bin`, `.chd` hoặc `.pbp` tự dump.
- Save/Load: 20 slot có ảnh xem trước.
- Thư viện game (tối đa 10, vuốt lên để xem): chạm để mở, đè 3 giây để xóa, ảnh nhỏ chụp lúc chơi gần nhất.
- BIOS: chọn một thư mục chứa các file BIOS; app tự nhận vùng J, U, E và core tự lấy đúng BIOS theo đĩa.
- −1 / +1 Frame: chỉ khi Pause.
- ⏩ Tua nhanh: chạm để bật / tắt, giữ để chọn tốc độ.
- Cheat: mã GameShark, loại 30, 80, D0–D3, E0–E3, 10, 11, 20, 21, 50.
- Hold: khi Pause, bấm đúp nút hoặc hướng để giữ / thả.
- Nút CRT: chạm để bật / tắt sọc CRT, đè 3 giây mở bộ lọc (Scale2x, khử sọc, độ phân giải 2x).
- Rec: ghi input theo numpad notation. Video: Normal (hình + tiếng) hoặc Frames (MP4 có tiếng, GIF không tiếng).
- Video xuất ra nằm ở `Movies/PSneoTAS/`.

## Giới hạn hiện tại
- Memory card không được lưu lại sau khi đóng app, hãy dùng save slot.
- Chưa hỗ trợ game nhiều đĩa và analog.
- Cập nhật core có thể làm save slot cũ không nạp được.
