# PSneo TAS
Giả lập PS1 cho Android (arm64, Android 11+) dành cho làm TAS. Core: [Beetle PSX](https://github.com/libretro/beetle-psx-libretro) (GPLv2), tải lúc build.

## Cài
Mỗi lần code được đẩy lên nhánh `main`, GitHub Actions build APK và đăng ở mục **Releases**.

## Dùng
- Cần BIOS PS1 (512 KB) và game `.cue`+`.bin`, `.chd` hoặc `.pbp` tự dump.
- Save/Load: chạm để dùng slot hiện tại, giữ để chọn slot.
- GIỮ: bật để chạm nút nào thì nút đó được đè sẵn, rồi bấm +1 Frame.
- Rec/Play: chuyển giữa ghi và phát movie. Reset: phát lại từ khung 0.
- File nằm ở `PSneoTAS/` trong bộ nhớ máy.

## Giới hạn hiện tại
- Memory card không được lưu lại sau khi đóng app, hãy dùng save slot.
- Chưa hỗ trợ game nhiều đĩa và analog.
- Cập nhật core có thể làm movie cũ bị lệch (desync).
