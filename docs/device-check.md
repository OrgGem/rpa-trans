# Kiểm tra trên Android thật

Chưa có xác nhận thử nghiệm trên điện thoại thật với dịch vụ trả phí. Dùng danh sách sau cho lần kiểm tra có sự đồng ý của người tham gia. Không lưu bản ghi hay mã phiên trong báo cáo.

Ghi phiên bản APK, điện thoại, Android, tên tai nghe, mạng, chế độ và thời gian thử. Ghi riêng thời gian từ đầu lời nói đến chữ tiếng Việt đầu tiên và đến khi nghe giọng dịch. Thử nhiều lượt để nhận ra độ trễ tích lũy.

| Tình huống | Thao tác | Quan sát cần ghi |
| --- | --- | --- |
| Nâng cấp API 0.4.1 | Cài đè lên bản API 0.4.0 có khóa đã lưu. Mở ứng dụng trước khi kết nối tai nghe. | Không phải nhập lại khóa. Khi tai nghe sẵn sàng, công tắc giọng AI tự bật nếu người dùng chưa tự chọn. |
| Kết nối sau khi mở ứng dụng | Tự tắt giọng AI, ngắt rồi kết nối lại tai nghe. Mở phiên phụ đề, thử ngắt và kết nối tai nghe lần nữa. | Giữ lựa chọn chỉ đọc chữ, không tự phát giọng trong phiên. |
| Nhiều đầu ra | Kết nối hai thiết bị phát Bluetooth. Chọn tai nghe thứ hai làm đầu ra đa phương tiện rồi bắt đầu. Ngắt tai nghe đang phát. | Xác nhận đúng tai nghe đã chọn và phiên dừng khi ngắt. Không phát tiếp sang thiết bị còn lại. |
| Cài song song bản API | Trên máy có bản đầy đủ 0.3.1, cài RPA Trans API. Mở từng biểu tượng rồi đổi hoặc xóa khóa riêng của bản API. | Bản xanh dương chỉ có Ultra Live và Dịch nhanh. Khóa đã lưu và bốn chế độ của bản xanh lục không đổi. |
| Bản API không có mô hình trên máy | Thử tiếng Anh và Trung ở Ultra Live rồi Dịch nhanh. Ngắt mạng, dừng và thử mở lại. | Mỗi lần chỉ mở một phiên dịch. Khi mất mạng phải có báo lỗi. Không có bước tải mô hình hay thu mẫu giọng. |
| Khởi động Ultra Live sau khi cài 0.3.1 | Cài đè APK release lên 0.3.0. Tắt hẳn ứng dụng, mở lại và bắt đầu Ultra Live với phụ đề. Dừng rồi thử lại từ lúc mở ứng dụng với tai nghe và giọng AI. | Cả hai lần đều qua bước “Đang kết nối Ultra Live” và đến “Đang dịch trực tiếp” khi mạng, mã phiên và thiết bị hợp lệ. Không bị văng ở lần nạp WebRTC đầu tiên. |
| Nâng cấp từ 0.2.0 | Cài đè APK release 0.3.0 trên bản 0.2.0 đã lưu API key. | Còn trạng thái đã lưu, mở được phiên mới với Ultra Live được chọn sẵn. |
| Ultra Live liên tục | Đợi “Đang dịch trực tiếp”. Đọc liên tục 20–30 giây bằng tiếng Anh, thử lại với tiếng Trung và so sánh cùng nội dung ở Dịch nhanh, Tự động. | Ghi xem đã nghe tiếng Việt trước khi người nói dừng hay chưa, thời điểm phụ đề Việt xuất hiện, RTT, bộ đệm, giọng đầu tiên và độ trễ cảm nhận. Tách số đo minh họa khỏi số đo thực. |
| Ultra Live khi kết nối | Dừng khi đang mở WebRTC, quay lại rồi thử với mạng chặn WebRTC. | Không tự mở phiên khác. Không phát hoặc ghi âm sau khi dừng. Có thể chọn Dịch nhanh thủ công. |
| Ultra Live mất micrô | Thu hồi quyền micrô hoặc chuyển sang cuộc gọi trong khi nghe. | Xác nhận dừng thu phát, không tự khởi động lại phiên. |
| Lần đầu nhập API key | Dùng khóa thử riêng có hạn mức. Thử từ chối micrô, sau đó cho phép và bắt đầu dịch. | Khi từ chối quyền, không lưu khóa và không xin mã. Khi cấp quyền, ứng dụng lấy mã và dịch. |
| Mở lại | Dừng phiên, thoát ứng dụng và khởi động lại. Nhấn Bắt đầu dịch sau khi xác nhận. | Hiện trạng thái đã lưu, ô nhập không chứa khóa. Lấy mã mới và mở được phiên kể cả sau 10 phút. |
| Đổi và xóa khóa | Đổi sang khóa sai, hủy thay đổi, thử mã tạm thời rồi xóa khóa. Mở lại sau mỗi bước. | Khóa cũ vẫn dùng được sau khi khóa mới bị từ chối hoặc dùng mã tạm. Sau khi xóa phải nhập lại. Thông báo lỗi không chứa khóa. |
| Hủy lúc chờ mã | Nhấn Dừng hoặc Home khi hiện thông báo lấy mã. | Không có phiên tự mở, thu âm hoặc phát tiếng sau khi rời ứng dụng. |
| Đường âm thanh | Thử Ultra Live và Dịch nhanh với A2DP và LE Audio nếu có. Chọn tai nghe làm đầu ra đa phương tiện. Đặt điện thoại gần người nói, người đeo tai nghe đứng cách xa. Đọc hai câu khác nhau lần lượt cạnh điện thoại và cạnh tai nghe. | Dòng “Micrô điện thoại → tai nghe Bluetooth” chỉ hiện khi đã xác nhận cả hai đường. Đối chiếu phụ đề với câu cạnh điện thoại. Kiểm tra âm thanh dịch phát ở tai nghe. |
| Chỉ có kết nối gọi thoại | Tắt âm thanh đa phương tiện của tai nghe, giữ khả năng gọi thoại. Bật giọng AI và thử bắt đầu. | Ứng dụng báo cần tai nghe có đầu ra đa phương tiện, không kích hoạt micrô tai nghe hay phát qua loa. |
| Tiếng Anh | Nói “Our train leaves at nine thirty from platform three.” | Dịch đúng 9 giờ 30 và sân ga số 3. Đối chiếu cả chữ và tiếng. |
| Tiếng Trung | Nói “我们明天下午三点在图书馆门口见。” | Dịch đúng thời điểm và địa điểm hẹn. Ở Dịch nhanh, thử lại với cả Tự động lẫn Tiếng Trung. |
| Chọn nguồn ở các chế độ WebSocket | Xen một câu tiếng Trung vào giữa hai câu tiếng Anh rồi đảo ngược. | Ghi nhận lọt tiếng, mất chữ hay cắt câu khi chọn từng bộ lọc. |
| Nói lần lượt | A, B, C lần lượt nói, nghỉ giữa câu, sau đó A, C, B. Đổi tốc độ nói. | Ghi nhãn A/B/C thực tế, số lần nhầm người, thiếu câu, mức dễ phân biệt giọng. |
| Nói cùng lúc | Mỗi người đọc mẫu riêng 4 giây. Sau đó nói ba câu khác nhau chồng nhau trong khoảng 2 giây. | Đếm câu đủ ý, thiếu, trùng hoặc sai người. Nghe xem bản dịch có bị đè nhau không. Kiểm tra độ nóng máy và độ trễ khi thử lâu hơn. |
| Ngắt tai nghe | Rút kết nối trong khi phát, rồi thử đổi sang loa máy. Dùng câu thử không riêng tư. | Phiên dừng và báo lý do. Ghi nhận nếu dù chỉ một phần âm thanh lọt ra loa ngoài. |
| Chỉ phụ đề | Tắt Giọng AI qua Bluetooth và ngắt tai nghe. | Có phụ đề, không phát giọng qua loa. |
| Mất mạng và rời app | Chuyển chế độ máy bay, bấm Home, khóa màn hình hoặc bấm Dừng khi đang lấy mẫu ở các lần khác nhau. | Không phát lại âm thanh cũ, không tự mở phiên mới, kiểm tra chỉ báo micrô tắt. |

Khi nghe một bài giảng, ưu tiên Ultra Live. Hai chế độ nhóm tốn ba phiên kết nối. Nếu dùng mã tạm thời thủ công, nhập lại mã còn hạn cho lần dịch tiếp theo.
