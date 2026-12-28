# WizkTerm trên Android ARM64

## Đổi từ bản cũ

Bản này dùng ID `w.wizkterm`. Android cài nó thành ứng dụng riêng và giữ nguyên bản
`com.wizkterm`. Cả hai có thể cùng hiển thị tên WizkTerm. Hãy giữ bản cũ cho tới khi
đã chuyển đủ dự án và dữ liệu cần thiết.

1. Mở bản mới và chạy `echo "$PREFIX"`. Kết quả cần là `/data/data/w.wizkterm/files/usr`.
2. Chép mã nguồn và các tệp cá nhân cần dùng từ thư mục home cũ. Xem lại đường dẫn
   tuyệt đối trong cấu hình shell, môi trường ảo và các script tự viết.
3. Dùng `pkg update` và `pkg upgrade` trong bản mới. Cài lại công cụ bằng `pkg install`.
   Tạo lại các môi trường ảo có chứa đường dẫn cũ.

Không khôi phục cả thư mục `usr`, cơ sở dữ liệu dpkg hoặc nguồn APT của bản cũ
vào bản mới. Gói được biên dịch cho `com.wizkterm` có đường dẫn dài hơn 2 byte.
Các plugin Android dùng chung UID cũng cần đúng ID và chữ ký của bản WizkTerm mới.

## Cơ chế cập nhật

Bản ARM64 dùng [bootstrap APT Android 7 của Termux](https://github.com/termux/termux-packages/releases/tag/bootstrap-2026.12.27-r1%2Bapt.android-7).
Gradle đối chiếu SHA-256 của bản tải về trước khi tạo bootstrap cho WizkTerm.
Chương trình Go thay `com.termux` bằng `w.wizkterm` trong đường dẫn, nội dung tệp,
liên kết và thông tin dpkg, rồi cập nhật danh sách MD5. Cả hai ID dài 10 byte.
Bộ khóa và các nguồn APT đi kèm bootstrap vẫn thuộc Termux.

Khi cài hoặc nâng cấp, `pkg` và `apt` đều gọi `$PREFIX/bin/dpkg`. Tập lệnh này
chuyển các gói sang bản tạm trong `$PREFIX/tmp` và gọi `dpkg.distrib`. Quy trình
này cũng áp dụng cho `dpkg -i` và lô cài đặt `--recursive`. Tệp .deb gốc và bộ
nhớ đệm của APT không bị sửa. Cần đủ chỗ trống cho các bản tạm trong lúc cài.

Hai mục chuyển hướng của dpkg bảo vệ `bin/dpkg` và `libexec/termux-am/am.apk`.
WizkTerm tạo lại công cụ [TermuxAm](https://github.com/termux/TermuxAm/tree/v0.8.1)
với ID của ứng dụng để các lệnh như `termux-open` và `termux-setup-storage` gọi
đúng ứng dụng. Không cài riêng tệp `am.apk`.

## Kiểm tra môi trường APT

WizkTerm kiểm tra ngầm khi mở phiên terminal thông thường đầu tiên. Phiên
cứu hộ (Failsafe) bỏ qua bước này. Để kiểm tra lại trong lúc dùng app, mở
**Settings → WizkTerm → Kiểm tra môi trường APT** (Check APT environment).

Nếu tệp bị thiếu, khác nội dung trong APK hoặc sai quyền, app liệt kê các
tệp cần thay. Chọn **Sửa** để lấy đúng những tệp đó từ APK hiện tại. Các
chỉnh sửa riêng trong tệp được chọn sẽ bị thay thế. Chọn **Hủy** để giữ
nguyên môi trường. Thao tác này chỉ hỗ trợ ba tệp dưới đây trong `$PREFIX`.

- `bin/dpkg` là tập lệnh gọi trình quản lý gói thật.
- `libexec/wizkterm/relocate-debs` chuyển đổi đường dẫn trong các gói.
- `libexec/termux-am/am.apk` giúp lệnh Android dùng đúng ID ứng dụng.

Nếu APT hoặc dpkg đang giữ khóa, đợi tác vụ kết thúc rồi kiểm tra lại.
Không xóa tệp khóa. Nếu thiếu `bin/dpkg.distrib`, sai thông tin chuyển hướng
hoặc có liên kết bất thường, app báo đường dẫn và dừng sửa. Phiên terminal
vẫn mở. Không có bước cài lại `usr`, tải gói, đổi nguồn APT hoặc ghi lại
cơ sở dữ liệu dpkg. Kết quả này chỉ phản ánh các tệp hỗ trợ của WizkTerm.

## Dành cho người build

Dùng JDK 17, Android SDK và NDK theo `gradle.properties`, cùng Go 1.22 trở lên
trong `PATH` của máy build. Công cụ Go chỉ dùng thư viện chuẩn. Trên máy build,
`./gradlew :app:assembleDebug` tạo APK tại `app/build/outputs/apk/debug/`.
Có thể chạy riêng bộ kiểm thử bộ chuyển đổi bằng `cd tools/termux-relocate`
rồi `go test ./...`. Ca kiểm thử gói XZ cần lệnh `xz`.

Khi đổi bootstrap, cập nhật URL và SHA-256 trong `app/build.gradle`. Khi đổi
TermuxAm, cập nhật phiên bản và SHA-256 trong `termux-am/build.gradle`.
Xem [nguồn gốc mã chuyển đổi](../tools/termux-relocate/NOTICE.md).
