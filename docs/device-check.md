# Kiểm tra trên Android thật

Chưa có xác nhận thử nghiệm trên điện thoại thật với dịch vụ trả phí. Dùng danh sách sau cho lần kiểm tra có sự đồng ý của người tham gia. Không lưu bản ghi hay mã phiên trong báo cáo.

Ghi phiên bản APK, điện thoại, Android, tên tai nghe, mạng, chế độ và thời gian thử. Ghi riêng thời gian từ cuối câu gốc đến chữ tiếng Việt đầu tiên và đến khi nghe giọng dịch. Thử nhiều lượt để nhận ra độ trễ tích lũy.

| Tình huống | Thao tác | Quan sát cần ghi |
| --- | --- | --- |
| Lần đầu nhập API key | Dùng khóa thử riêng có hạn mức. Thử từ chối micrô, sau đó cho phép và bắt đầu dịch. | Khi từ chối quyền, không lưu khóa và không xin mã. Khi cấp quyền, ứng dụng lấy mã và dịch. |
| Mở lại | Dừng phiên, thoát ứng dụng và khởi động lại. Nhấn Bắt đầu dịch sau khi xác nhận. | Hiện trạng thái đã lưu, ô nhập không chứa khóa. Lấy mã mới và mở được phiên kể cả sau 10 phút. |
| Đổi và xóa khóa | Đổi sang khóa sai, hủy thay đổi, thử mã tạm thời rồi xóa khóa. Mở lại sau mỗi bước. | Khóa cũ vẫn dùng được sau khi khóa mới bị từ chối hoặc dùng mã tạm. Sau khi xóa phải nhập lại. Thông báo lỗi không chứa khóa. |
| Hủy lúc chờ mã | Nhấn Dừng hoặc Home khi hiện thông báo lấy mã. | Không có phiên tự mở, thu âm hoặc phát tiếng sau khi rời ứng dụng. |
| Đường âm thanh | Chọn tai nghe Bluetooth làm đầu ra. Đặt điện thoại gần người nói và đứng xa điện thoại khi đeo tai nghe. | Thu từ micrô điện thoại. Giọng dịch chỉ ra tai nghe. |
| Tiếng Anh | Nói “Our train leaves at nine thirty from platform three.” | Dịch đúng 9 giờ 30 và sân ga số 3. Đối chiếu cả chữ và tiếng. |
| Tiếng Trung | Nói “我们明天下午三点在图书馆门口见。” | Dịch đúng thời điểm và địa điểm hẹn. Thử lại với cả Tự động lẫn Tiếng Trung. |
| Chọn nguồn | Xen một câu tiếng Trung vào giữa hai câu tiếng Anh rồi đảo ngược. | Ghi nhận lọt tiếng, mất chữ hay cắt câu khi chọn từng bộ lọc. |
| Nói lần lượt | A, B, C lần lượt nói, nghỉ giữa câu, sau đó A, C, B. Đổi tốc độ nói. | Ghi nhãn A/B/C thực tế, số lần nhầm người, thiếu câu, mức dễ phân biệt giọng. |
| Nói cùng lúc | Mỗi người đọc mẫu riêng 4 giây. Sau đó nói ba câu khác nhau chồng nhau trong khoảng 2 giây. | Đếm câu đủ ý, thiếu, trùng hoặc sai người. Nghe xem bản dịch có bị đè nhau không. Kiểm tra độ nóng máy và độ trễ khi thử lâu hơn. |
| Ngắt tai nghe | Rút kết nối trong khi phát, rồi thử đổi sang loa máy. Dùng câu thử không riêng tư. | Phiên dừng và báo lý do. Ghi nhận nếu dù chỉ một phần âm thanh lọt ra loa ngoài. |
| Chỉ phụ đề | Tắt Giọng AI qua Bluetooth và ngắt tai nghe. | Có phụ đề, không phát giọng qua loa. |
| Mất mạng và rời app | Chuyển chế độ máy bay, bấm Home, khóa màn hình hoặc bấm Dừng khi đang lấy mẫu ở các lần khác nhau. | Không phát lại âm thanh cũ, không tự mở phiên mới, kiểm tra chỉ báo micrô tắt. |

Nếu chỉ cần nghe một bài giảng, dùng Dịch nhanh. Hai chế độ nhóm tốn ba phiên kết nối. Nếu dùng mã tạm thời thủ công, nhập lại mã còn hạn cho lần dịch tiếp theo.
