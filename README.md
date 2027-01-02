# RPA Trans

Nghe hội thoại qua micrô điện thoại, đọc phụ đề song ngữ và nghe bản dịch tiếng Việt qua tai nghe Bluetooth. Bản thử nghiệm dành cho Android 9 trở lên, CPU **ARM64**. Cần Internet và quyền sử dụng OpenAI Realtime Translation có tính phí.

<p>
  <img src="docs/setup.png" alt="Nhập API key và chọn chế độ dịch" width="260">
  <img src="docs/ultra.png" alt="Phụ đề trực tiếp và độ trễ WebRTC" width="260">
  <img src="docs/live.png" alt="Ví dụ phụ đề riêng của ba người nói" width="260">
</p>

*Ảnh giao diện mô phỏng trên Android 15 với câu thoại và số đo minh họa.*

## Chọn bản cài 0.4.1

| Ứng dụng | Chế độ | Xử lý giọng nói |
| --- | --- | --- |
| **RPA Trans API** · biểu tượng xanh dương | Ultra Live, Dịch nhanh | Một phiên OpenAI cho phụ đề và giọng dịch. Không tải hay chạy mô hình AI trên điện thoại. |
| **RPA Trans** · biểu tượng xanh lục | Cả bốn chế độ | Bổ sung mô hình trên máy để phân biệt hoặc tách người nói trong hai chế độ nhóm. |

Hai ứng dụng có thể cài song song. Mỗi bản lưu khóa riêng bằng Android Keystore. Khi mở **RPA Trans API** lần đầu, nhập API key hoặc dùng mã phiên tạm thời. Phiên dịch dùng dịch vụ OpenAI API có tính phí. Bạn vẫn cần Internet trong suốt phiên.

Với bản API, điện thoại thu âm, truyền tiếng, hiển thị phụ đề và phát qua Bluetooth. OpenAI nhận dạng lời nói bằng `gpt-realtime-whisper` và dịch trực tiếp thành giọng tiếng Việt bằng `gpt-realtime-translate`. Nếu có nhiều người, bạn sẽ nghe bản dịch chung. Ưu tiên **Ultra Live** với ngôn ngữ tự động. Khi cần dùng **Dịch nhanh**, tùy chọn tiếng Anh hoặc tiếng Trung chỉ lọc chữ Latin hoặc chữ Hán trên phụ đề gốc, nên có thể lẫn với các ngôn ngữ cùng hệ chữ.

## Dùng thử

1. Cài APK của bản đã chọn. Nếu đã có RPA Trans 0.3.1, bạn có thể giữ nguyên và cài thêm RPA Trans API. Khi cập nhật cùng một ứng dụng, hãy dùng APK release có cùng chữ ký để giữ khóa đã lưu.
2. Kết nối tai nghe và chọn tai nghe làm **đầu ra đa phương tiện** trên Android. Kiểm tra tên thiết bị vì cả loa Bluetooth và hệ thống trên xe cũng có thể dùng A2DP. Nếu mở ứng dụng trước khi kết nối tai nghe, màn hình cài đặt sẽ cập nhật khi tai nghe sẵn sàng. Nếu bạn đã tự tắt **Giọng AI qua Bluetooth** để chỉ xem chữ, hãy bật lại khi muốn nghe.
3. Trên điện thoại cá nhân, dán [API key của dự án OpenAI](https://platform.openai.com/api-keys) bắt đầu bằng `sk-` vào ô **OpenAI API key**. Bạn cũng có thể [tạo mã tạm thời](#ma-phien) và dán `ek_…` để dùng một lần. Giữ chế độ mặc định **Ultra Live · WebRTC** và kiểm tra đã bật **Giọng AI qua Bluetooth**.
4. Xin sự đồng ý của những người tham gia, đánh dấu xác nhận, nhấn **Bắt đầu dịch**, cấp quyền micrô. Nếu dùng API key, ứng dụng tự xin mã phiên mới từ OpenAI mỗi lần bắt đầu. Đợi dòng **Đang dịch trực tiếp** rồi đặt điện thoại gần người nói. Giữ ứng dụng trên màn hình trong suốt phiên.
5. Chờ nghe hết câu cuối trước khi nhấn **Dừng dịch**. Nút này bỏ ngay phần đang chờ phát. Chọn **Xóa phụ đề và quay lại** để bắt đầu phiên mới.

### Đặt điện thoại gần người nói, nghe dịch qua tai nghe

Trong **Ultra Live** và **Dịch nhanh**, đợi dòng **Micrô điện thoại → tai nghe Bluetooth**. Dòng này chỉ hiện khi ứng dụng đã xác nhận Android đang thu bằng micrô tích hợp và phát qua Bluetooth. Bạn có thể đeo tai nghe và đặt điện thoại trên bàn gần người nói.

Ứng dụng yêu cầu đường phát đa phương tiện A2DP hoặc LE Audio, tránh dùng đường gọi thoại kèm micrô tai nghe. Nếu có nhiều đầu ra Bluetooth, hãy chọn đúng tai nghe trong trình chọn đầu ra đa phương tiện của Android trước khi bắt đầu. Nếu chỉ có kết nối cuộc gọi, hãy bật âm thanh đa phương tiện cho tai nghe. Nếu máy vẫn không cho phép tách đường thu và phát, bạn có thể tắt giọng AI để đọc phụ đề.

## Quản lý API key trên điện thoại

Từ bản 0.2.0, lần đầu OpenAI cấp mã phiên thành công, ứng dụng mã hóa API key bằng AES-256-GCM với khóa do [Android Keystore](https://developer.android.com/privacy-and-security/keystore) quản lý. Tệp mã hóa nằm trong thư mục riêng được loại khỏi bản sao lưu. Nếu lưu thất bại, ứng dụng báo lỗi và dừng phiên. Ứng dụng dùng mã tạm thời `ek_…` để mở kết nối WebRTC hoặc WebSocket. Không ghi mã phiên ra đĩa.

- [**Đã lưu API key OpenAI**](docs/saved.png) cho biết có khóa trên máy. Không cần nhập lại khi mở ứng dụng. Mỗi lần nhấn **Bắt đầu dịch**, ứng dụng giải mã khóa trong bộ nhớ để gọi HTTPS trực tiếp đến OpenAI.
- **Đổi khóa** mở ô nhập trống. Khóa cũ được giữ nếu OpenAI từ chối khóa mới. Dán `ek_…` tại đây để dùng riêng cho một lần dịch và giữ nguyên khóa đã lưu.
- **Xóa khóa** xóa khóa mã hóa và tệp trên máy. Nếu bị mất máy hoặc nghi ngờ lộ khóa, hãy thu hồi API key tại [OpenAI](https://platform.openai.com/api-keys).

Chỉ lưu khóa trên điện thoại cá nhân đáng tin cậy. Người dùng được ứng dụng trên máy mở khóa có thể phát sinh phí. Khóa có thể bị đọc khi ứng dụng đang chạy trên máy bị xâm nhập. [OpenAI khuyến nghị](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety) giữ API key trên máy chủ. Với bản phân phối cho nhiều người, hãy dùng dịch vụ cấp mã có xác thực. Không đóng gói khóa dùng chung trong APK.

<a id="ma-phien"></a>
## Tạo mã phiên thủ công (tùy chọn)

Dùng máy tính tin cậy có bản sao repo và [API key](https://platform.openai.com/api-keys) của dự án có hạn mức. Không đưa khóa chính vào APK, GitHub, ảnh chụp hay tin nhắn. Các lệnh bên dưới hỏi khóa ở chế độ ẩn nếu chưa có biến môi trường `OPENAI_API_KEY`.

```sh
git clone https://github.com/OrgGem/rpa-trans.git
cd rpa-trans
```

Trên macOS hoặc Linux có Bash, curl và jq, chạy

```sh
./scripts/session.sh
```

Trên Windows PowerShell, chạy

```powershell
.\scripts\session.ps1
```

Chỉ sao chép kết quả bắt đầu bằng `ek_` sang điện thoại bằng kênh riêng tư. Mã có hiệu lực **10 phút để mở phiên** và có thể mở nhiều phiên trong thời gian đó. Không chia sẻ mã hoặc chạy lệnh trong CI. Phiên đã mở có thể tiếp tục sau khi mã hết hạn. Ứng dụng chỉ dùng mã trong bộ nhớ. Nếu mã hết hạn, tạo mã khác.

Cả hai script gọi [API cấp mã tạm thời](https://developers.openai.com/api/reference/resources/realtime/subresources/translations/subresources/client_secrets/methods/create/) với [cấu hình tiếng Việt](scripts/session.json). Khi triển khai cho nhiều người, hãy dùng dịch vụ cấp mã có xác thực, giới hạn tần suất và ngân sách riêng.

## Chọn chế độ

| Chế độ | Cách hoạt động | Khi nào nên dùng |
| --- | --- | --- |
| **Ultra Live** | Một phiên WebRTC. Nhận tiếng Việt qua kênh âm thanh và phụ đề qua kênh dữ liệu riêng. Tự nhận ngôn ngữ. | Ưu tiên nghe dịch khi người đối diện còn nói. |
| Dịch nhanh | Một phiên WebSocket. Có bộ lọc ngôn ngữ dựa trên phụ đề gốc. | Khi cần chọn tiếng Anh hoặc tiếng Trung, hoặc mạng chặn WebRTC. |
| Nói lần lượt | CAM++ trên máy phân nhóm tối đa ba người A, B, C. Mỗi nhóm có một phiên dịch riêng. | Hội thoại có khoảng nghỉ giữa lượt. Không cần đọc mẫu trước. |
| Nói cùng lúc | VoxLock tách ba luồng trên máy rồi dịch bằng ba phiên riêng. | Thử nghiệm với đúng ba người đã đồng ý cho thu mẫu. Tốn CPU, RAM và pin. |

**Ultra Live** truyền âm thanh liên tục đến `gpt-realtime-translate` và phát giọng dịch ngay khi WebRTC có âm thanh. Ứng dụng không chờ hết câu, phụ đề nguồn hay một bước đọc văn bản riêng. Mô hình vẫn có thể cần thêm ngữ cảnh trước khi dịch. Chế độ này dùng một luồng giọng chung, không tách riêng A, B, C. Khi WebRTC không kết nối được, bạn có thể tự chọn **Dịch nhanh**. Ứng dụng không tự mở thêm phiên.

Bảng **Độ trễ WebRTC** cập nhật mỗi giây. Dấu … cho biết chưa đủ dữ liệu.

- **RTT** đo thời gian khứ hồi trên đường truyền WebRTC.
- **Bộ đệm** là thời gian trung bình các mẫu âm thanh đợi trong bộ đệm WebRTC giữa hai lần đo.
- **Giọng đầu tiên** ước tính từ lúc micrô thu tín hiệu rõ đầu tiên đến khi WebRTC chuyển âm thanh dịch đầu tiên cho Android phát. Nhiễu có thể làm lệch phép đo. Chỉ số này không tính phần trễ trong tai nghe Bluetooth.

**Hai chế độ nhóm mở ba phiên OpenAI tính phí riêng**, kể cả khi chỉ một người nói. Ba người có phụ đề riêng. Khi nhiều bản dịch về cùng lúc, ứng dụng xếp hàng để phát lần lượt qua tai nghe. Thứ tự nghe có thể khác thứ tự bắt đầu câu. Nếu tồn đọng quá nhiều, app sẽ báo lỗi và dừng. Tham khảo [giá của model dịch](https://developers.openai.com/api/docs/models/gpt-realtime-translate) và phí nhận dạng phụ đề nguồn.

Ở chế độ **Nói cùng lúc**, mỗi người lần lượt có 3 giây chuẩn bị và 4 giây nói một mình. Đọc một câu liên tục, rõ, giữ khoảng cách với điện thoại giống lúc trò chuyện. Hai người còn lại cần giữ yên lặng. Sau khi lấy đủ ba mẫu, chờ app báo đang dịch. Mẫu chỉ nằm trong RAM để tạo bộ lọc cục bộ. Không gửi giai đoạn thu mẫu đến OpenAI.

## Giới hạn cần biết

- **Ngôn ngữ.** OpenAI tự nhận dạng nguồn. Ở ba chế độ ngoài Ultra Live, **Tiếng Anh** và **Tiếng Trung** lọc kết quả trên điện thoại dựa vào phụ đề gốc. Âm thanh vẫn được gửi để xử lý. Tên riêng, câu quá ngắn, chữ Hán dùng trong ngôn ngữ khác và đổi ngôn ngữ giữa câu có thể làm lọc nhầm hoặc bỏ sót. Chọn **Tự động** khi hội thoại trộn nhiều tiếng.
- **Giọng nói.** [Realtime Translation](https://developers.openai.com/cookbook/examples/voice_solutions/realtime_translation_guide/readme) phỏng theo cao độ, sắc thái và nhịp điệu. Độ giống và sự ổn định của giọng thay đổi theo nguồn thu. Không có chức năng sao chép chính xác giọng thật hay lưu danh tính qua các phiên.
- **Độ trễ.** Chế độ lần lượt đợi tối đa 1,8 giây để phân tích mỗi cửa sổ, cộng thêm thời gian mạng, dịch và phát. Lượt ngắn dễ nhận nhầm người. Với một micrô, giọng giống nhau, tiếng ồn và nói chồng vẫn có thể gây lẫn, trùng hoặc mất lời. Chế độ cùng lúc có thể chậm hơn thời gian thực trên một số máy.
- **Quyền riêng tư.** Sau khi bắt đầu dịch, âm thanh được truyền liên tục đến OpenAI qua WebRTC ở Ultra Live hoặc WebSocket bảo mật ở các chế độ khác, kể cả khoảng lặng. App không lưu file ghi âm hoặc lịch sử hội thoại. Rời ứng dụng sẽ dừng micrô và xóa phụ đề khi màn hình ứng dụng bị ẩn. Cách nhà cung cấp xử lý dữ liệu tuân theo [chính sách API](https://developers.openai.com/api/docs/guides/your-data).
- **Bluetooth.** Ứng dụng thử đường phát bằng âm thanh im lặng và kiểm tra lại đường thu, phát trong khi chạy. Nếu phát hiện Android chuyển sang micrô tai nghe, mất kết nối hoặc đổi đầu ra, ứng dụng dừng phiên. Android có thể chuyển hướng phần đệm âm thanh trước khi báo thay đổi. Dùng chế độ phụ đề nếu không thể chấp nhận rủi ro này.

## Dựng APK

Cần Linux x86-64 hoặc macOS có bộ công cụ tương thích, Rust stable qua rustup, JDK 21, Android SDK 35, Build Tools 35.0.0, NDK 27.3.13750724, curl, unzip và tar có bzip2. Đặt `ANDROID_HOME` và `JAVA_HOME`. Script dùng Gradle Wrapper. Chỉ bản đầy đủ tải mô hình và thư viện Sherpa, có đối chiếu SHA-256 trước khi đóng gói.

### Release đã ký

Trỏ hai biến môi trường tới tệp khóa PKCS#12 và tệp mật khẩu một dòng trên máy tin cậy. Dùng đường dẫn tuyệt đối ngoài repo. Tên khóa mặc định là `rpa-trans`, có thể đổi bằng `RPA_TRANS_KEY_ALIAS`. Giữ bản sao khóa và mật khẩu ở hai nơi an toàn riêng biệt. Không commit, tải lên CI hoặc gửi kèm APK cho người cài.

```sh
sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;27.3.13750724"
export RPA_TRANS_KEYSTORE="$HOME/keys/RPA-Trans-Release.p12"
export RPA_TRANS_PASSWORD_FILE="$HOME/private/RPA-Trans-Release.pass"
./scripts/build-android.sh release api
adb install -r android/app/build/api/outputs/apk/release/app-release.apk
```

Để dựng bản đầy đủ, dùng `./scripts/build-android.sh release full`. Đường dẫn tương ứng là `android/app/build/outputs/apk/release/app-release.apk`. Lệnh cũ không có tham số thứ hai vẫn dựng bản đầy đủ.

Rust dùng mức tối ưu 3 và LTO toàn phần. Bản release bật R8, loại tài nguyên thừa và giữ các hàm JNI được Rust gọi theo tên. APK đầy đủ nén cả ba mô hình. Lần đầu dùng chế độ nhóm, ứng dụng giải nén các mô hình cần thiết vào bộ nhớ riêng. **Ultra Live** và **Dịch nhanh** không cần giải nén mô hình.

Script chạy lint và kiểm thử Android trước khi ký. [Bước kiểm tra APK](scripts/verify-release.sh) kiểm tra kiến trúc ARM64, các hàm JNI, căn chỉnh và chữ ký. Bước này từ chối bản API nếu chứa mô hình hoặc liên kết với thư viện suy luận cục bộ. Với bản đầy đủ, nó đối chiếu từng mô hình với tệp gốc. Trước khi phân phối hãy kiểm tra trên thiết bị đích. Xem [giấy phép trong ứng dụng](android/app/src/main/assets/licenses/NOTICE.txt).

### Kiểm thử và CI

Chạy `./scripts/build-android.sh release-unsigned api` hoặc `./scripts/build-android.sh release-unsigned full` để kiểm tra bản tối ưu khi không có khóa ký. APK chưa ký không cài được trực tiếp. Chạy `./scripts/build-android.sh debug` để tạo `android/app/build/outputs/apk/debug/app-debug.apk`. [GitHub Actions](https://github.com/OrgGem/rpa-trans/actions/workflows/android.yml) kiểm tra cả hai cấu hình và chỉ cung cấp bản debug để thử nghiệm.

## Mã nguồn và kiểm thử

- Rust quản lý [phiên và hàng đợi](src/lib.rs), [WebSocket OpenAI](src/wire.rs), [CAM++](src/speaker.rs), [VoxLock](src/isolate.rs), [lọc ngôn ngữ và xếp lượt phát](src/render.rs) và [JNI](src/bridge.rs).
- [Android Java](android/app/src/main/java/vn/orggem/interpret) xử lý giao diện, vòng đời, quyền micrô và phần cứng âm thanh. Ở Ultra Live, [RtcCall](android/app/src/main/java/vn/orggem/interpret/RtcCall.java) thiết lập WebRTC qua `/v1/realtime/translations/calls` và nhận phụ đề qua `oai-events`. [RtcAudio](android/app/src/main/java/vn/orggem/interpret/RtcAudio.java) kiểm tra đường micrô và tai nghe trước khi mở tiếng. Khi nâng SDK WebRTC, kiểm tra lại các trường thiết bị của SDK và thử cả bản đã tối ưu R8.
- Trong ba chế độ WebSocket, micrô cấp gói PCM16LE mono 24 kHz dài 40 ms. Rust ghép thành khung 200 ms theo [giao thức dịch](https://developers.openai.com/api/reference/resources/realtime/translation-client-events). Mỗi luồng không hoạt động nhận khoảng lặng để giữ đồng bộ thời gian.
- [VoxLock](https://k2-fsa.github.io/sherpa/onnx/speech-enhancement/voxlock.html) xử lý nội bộ ở 16 kHz. Chỉ đưa về 24 kHz sau khi tách. Các luồng được bảo vệ bằng hàng đợi có giới hạn và kiểm tra tín hiệu gần trùng.

```sh
cargo fmt --check
cargo clippy --locked --all-targets -- -D warnings
cargo test --locked --lib
cargo test --locked --no-default-features --lib
./scripts/test-jni.sh api
# Linux x86-64, kiểm tra với các mô hình và mẫu đi kèm từ bản phát hành sherpa-onnx
./scripts/test-models.sh
./scripts/test-jni.sh
# Sau khi dựng APK
(cd android && ./gradlew -PapiOnly=true :app:testDebugUnitTest)
(cd android && ./gradlew :app:testDebugUnitTest)
```

Các kiểm thử trên không gọi dịch vụ trả phí. Bộ mẫu kiểm tra sáu lượt A–B–C–A–C–B, ba kênh đầu ra trên một đoạn trộn, thứ tự phát và việc loại bỏ phiên cũ. Dùng [quy trình thực địa](docs/device-check.md) để kiểm tra dịch thật và tai nghe.
