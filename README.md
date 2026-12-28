# Rejoin cho Termux & Terminal

Chạy trên điện thoại (Termux) hoặc terminal. Cài đặt nhanh chỉ với 1 lệnh:

```bash
curl -fsSL https://raw.githubusercontent.com/vietphamhoccode/Autorejoinmobile/main/install.sh | bash
```

Trình cài **all-in-one**: nếu máy chưa có sẵn **Python**, **Pillow**, **Tesseract**, **ADB**, `git` hay `curl`, `install.sh` tự động cài đặt toàn bộ trên Termux (`pkg`) và các terminal khác (`apt`, `dnf`, `pacman`, `apk`, `brew`), giữ nguyên `~/rejoin/config.json` khi cập nhật và tạo lệnh `rejoinon`.

Hoặc cài như Python module:

```bash
pip install git+https://github.com/vietphamhoccode/Autorejoinmobile.git
```

Dừng lịch cũ trước khi cập nhật. Sau khi thiết lập root, ADB hoặc rish, gõ từ bất kỳ thư mục nào:

```bash
rejoinon
```

Chuyển sang Roblox, giữ Termux chạy nền. Ctrl+C trong phiên này hoặc buộc dừng Termux để tắt cả lịch và OCR. Vuốt khỏi danh sách gần đây có thể vẫn để dịch vụ chạy. Khi muốn bật lại, gõ rejoinon. Tool thử kết nối lại cổng ADB nội bộ đã dùng lần trước. Nếu Android đổi cổng hãy kết nối lại qua bash ~/rejoin/rejoin.sh pair.

Lệnh rejoinon lặp liên tục kể cả khi mode là once. Với watch, rejoinon tắt lịch định kỳ nhưng vẫn kiểm tra tiến trình và nút Reconnect. Nếu muốn hẹn đúng một lần thì đặt once và dùng bash ~/rejoin/rejoin.sh start. Lệnh start chạy tách khỏi terminal, dùng bash ~/rejoin/rejoin.sh stop để dừng.

## UGPhone có root và bản clone

Nếu chỉ dùng root, có thể bỏ android-tools trong lệnh pkg install. Dừng phiên đang chạy bằng Ctrl+C trước khi đổi chế độ hoặc package. Cài bản cập nhật bằng các lệnh đầu trang. Chạy lần lượt

    rejoinon root
    rejoinon packages

Cấp quyền root cho Termux trên máy của bạn. Công cụ dùng su -c và kiểm tra UID 0. Lệnh root lưu backend là su trong ~/rejoin/config.json. Khi treo lâu, Termux cần chạy được su mà không bị hỏi lại ở mỗi lần kiểm tra.

Lệnh packages liệt kê các ứng dụng có thể mở link đang cấu hình. Với link VIP HTTPS, danh sách có thể chứa trình duyệt. Chỉ chọn đúng package Roblox của bạn. Ví dụ nếu danh sách có bản clone tên net.example.Clone_03, dùng

    rejoinon use net.example.Clone_03
    rejoinon check
    rejoinon

Thay tên ví dụ bằng package thật. Mỗi phiên chỉ theo dõi một package. Lệnh use kiểm tra ứng dụng nhận link trước khi lưu, giữ nguyên cấu hình nếu kiểm tra thất bại. Lệnh check không kiểm tra được quyền vào server. Clone chạy trong vùng ảo không có package Android riêng, không đăng ký link Roblox hoặc có tên tiến trình khác package có thể không tương thích. Nếu chọn sai, dừng và chạy rejoinon use com.roblox.client để chọn lại bản quốc tế. Dùng rejoinon status để xem lịch và rejoinon stop để dừng từ phiên khác.

## Tự mở lại và đọc nhật ký

Khi dùng rejoinon, tool kiểm tra tiến trình của package đã chọn khoảng 2 giây một lần, kể cả khi tắt OCR. Nếu không thấy tiến trình, tool đợi 5 giây rồi kiểm tra lại. Nếu Roblox vẫn tắt, tool mở link VIP hoặc Place ID đã cấu hình và tính lại lịch từ đầu. Nếu Roblox tự chạy lại, tool hủy lần mở này. Khi vừa gửi lệnh mở, tool cho ứng dụng tối đa 20 giây khởi động trước khi thử lại. Nếu không đọc được trạng thái qua backend đã chọn, tool tạm hoãn. Roblox đang ở trang chủ hoặc chạy nền vẫn được tính là đang chạy.

Nhật ký hiển thị giờ, nhóm sự kiện và nội dung. CHỜ là đang đợi xác nhận, MỞ là chuẩn bị mở game, OK xác nhận kết quả từng bước, LỊCH báo giờ tiếp theo, OCR báo thao tác trên màn hình và LỖI báo sự cố. Xem lại bằng tail -n 20 ~/.rejoin/log. Dùng NO_COLOR=1 rejoinon nếu muốn tắt màu.

## Chọn quyền

- Android 11 trở lên có Gỡ lỗi không dây. Kết nối Wi-Fi, bật Tùy chọn nhà phát triển → Gỡ lỗi không dây. Mở Termux và Cài đặt ở chế độ chia đôi màn hình. Chọn 5 trong menu, chọn Ghép nối thiết bị bằng mã trên Android. Nhập cổng trong hộp ghép nối và mã khi adb hỏi. Sau đó nhập cổng ở dòng địa chỉ IP và cổng của trang Gỡ lỗi không dây. Hai cổng thường khác nhau. Nếu đã ghép, Enter bỏ qua cổng đầu. Script chỉ kết nối 127.0.0.1. Một số máy chặn kết nối nội bộ, có thể dùng Shizuku.
- Shizuku đang chạy. Xuất rish và rish_shizuku.dex từ mục dùng Shizuku trong ứng dụng terminal, sao chép cả hai vào thư mục HOME của Termux. Nếu bản rish yêu cầu sửa PKG, thay PKG bằng com.termux trong file rish. Chạy chmod 400 ~/rish_shizuku.dex rồi sh ~/rish -c id và cấp quyền cho Termux. Script ưu tiên rish khi có mặt. Ép dùng ADB bằng REJOIN_MODE=adb bash ~/rejoin/rejoin.sh.
- Máy root. Dùng rejoinon root để lưu chế độ su. Dùng rejoinon auto để quay về rish hoặc ADB.


Trên MuMu Android 12 đã bật ADB cổng 5555, chạy adb connect 127.0.0.1:5555 trong Termux rồi bash ~/rejoin/rejoin.sh check. Nếu mất ADB, kiểm tra lại bằng adb devices.

## Cấu hình

Chạy cd ~/rejoin rồi nano config.json. Lưu bằng Ctrl+O, Enter, Ctrl+X. Dừng và chạy lại để áp dụng.

- place_id mặc định 2753915549. vip_link để trống sẽ vào game công khai.
- vip_link nhận nguyên link HTTPS dạng www.roblox.com/share?code=…&type=Server hoặc www.roblox.com/games/2753915549/…?privateServerLinkCode=… . Dán link mời thực tế trong dấu ngoặc kép. Không chia sẻ file chứa link riêng. Link VIP được ưu tiên khi mở lại theo lịch. Mã share không cho biết Place ID nên tự kiểm tra đúng game. Tool không chuyển sang public khi link VIP lỗi.
- package mặc định com.roblox.client (Roblox quốc tế). Đổi bằng rejoinon use hoặc nhập tên package Android trong config.json.
- minutes từ 1 đến 1440. mode là loop để lặp, once để chạy một lần rồi dừng cả OCR, watch để chỉ bấm Reconnect. Hẹn giờ bắt đầu từ khi chạy lệnh. Bấm Reconnect không đặt lại lịch.
- auto_reconnect bật bằng true, tắt bằng false. scan_seconds 5–300, cooldown_seconds 15–3600. Mặc định kiểm tra sau mỗi 12 giây cộng thời gian xử lý, nghỉ 45 giây sau khi bấm.

## Sử dụng

    cd ~/rejoin
    bash rejoin.sh check
    bash rejoin.sh start
    bash rejoin.sh status
    bash rejoin.sh stop

Sau khi start chuyển ngay vào Roblox. Mục 1 chạy theo config. Mục 7 hoặc bash rejoin.sh watch chỉ theo dõi mất kết nối. Mục 6 là lịch thủ công cho bản quốc tế, bỏ qua cấu hình và OCR. Lệnh check kiểm tra trình xử lý link, không xác minh quyền vào server.

Khi Roblox ở trước, tool chụp màn hình để đọc chữ bằng Tesseract trong bộ nhớ trên máy. Tool tìm thông báo mất kết nối kèm nút Reconnect hoặc Kết nối lại, xác nhận vị trí qua hai lần quét rồi kiểm tra ứng dụng trước khi bấm. Nút này kết nối lại phiên đang chơi. Nếu chỉ có Leave, tool không bấm. OCR có thể đọc sai, nhất là tiếng Việt hoặc giao diện tùy chỉnh. Bản này đi kèm dữ liệu OCR tiếng Việt [vie.traineddata](https://github.com/tesseract-ocr/tessdata_fast) theo Apache 2.0. Đổi tên file này rồi khởi động lại lịch nếu muốn dùng mô hình tiếng Anh của Termux. Không lưu hoặc gửi ảnh ra ngoài. OCR tiêu tốn pin.

Thử nhận diện mà không bấm bằng lệnh sau, chuyển lại Roblox trong vòng 5 giây rồi xem kết quả ở Termux.

    sleep 5 && bash rejoin.sh probe

Giữ màn hình mở khóa và cho phép Termux chạy nền, đặt pin Không hạn chế. Nếu Android tắt tiến trình, chạy stop rồi hẹn lại. Xem ~/.rejoin/log và ~/.rejoin/output khi gặp lỗi. Nếu đổi cổng ADB, dùng mục 5. Tắt gỡ lỗi sau khi dùng. Hẹn giờ đóng ứng dụng đã cấu hình kể cả khi đang chơi game khác. Không bảo đảm cùng server hoặc kết nối thành công.

## Kiểm thử

    python test_monitor.py
    bash test.sh

Các bài test dùng dữ liệu và lệnh Android mô phỏng. Tài liệu [Roblox](https://create.roblox.com/docs/production/promotion/deeplinks) và [Android ADB](https://developer.android.com/tools/adb).


