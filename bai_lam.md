# Bài làm CinemaBox – Database + Backend

Họ tên: Trần Nguyễn Hữu Khánh
Mã sinh viên: PTIT-HCM-086
Lớp: KS24-HCM-CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/movies/{id}/showtimes
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Mình khoá tuần tự theo từng `showtimeId` bằng `ReentrantLock(true)` ở `BookingService`, bọc ngoài `TransactionTemplate`, rồi mới đọc suất chiếu bằng `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) và thêm `CHECK (available_seats >= 0)` trong `schema.sql`. Làm vậy giúp các suất chiếu khác nhau vẫn chạy song song, còn các request vào cùng một suất sẽ xếp hàng chờ trên JVM thay vì giữ kết nối HikariCP chờ khoá H2 dễ bị `LOCK_TIMEOUT` khi `FakePaymentGateway` mất 80 ms mỗi lần gọi. Quan trọng hơn, ghế chỉ bị trừ sau khi thanh toán thành công nên nếu một giao dịch bị từ chối tiền thì các request hợp lệ đi sau vẫn thấy đủ ghế để đặt. Mình đã kiểm chứng bằng test `concurrentBookingsNeverOversellAndPreserveSeatInvariants` (20 luồng đặt cùng lúc suất 10 ghế) và `databaseConstraintPreventsNegativeAvailableSeats`.

### Cách bạn hoàn tác khi thanh toán lỗi

Luồng kiểm tra ghế, tính tiền, gọi `PaymentGateway.charge` và lưu kết quả đều nằm trong cùng một transaction của `TransactionTemplate`. Khi cổng thanh toán ném `PaymentFailedException`, transaction tự rollback và `GlobalExceptionHandler` trả về HTTP `402` với mã `PAYMENT_FAILED`. Do phần cập nhật `available_seats` và tạo `Booking` chỉ thực hiện sau khi `charge` trả mã giao dịch, trường hợp thanh toán lỗi sẽ không làm hụt ghế của suất chiếu và không để lại vé `CONFIRMED` nào. Mình đã kiểm tra trường hợp này qua test `paymentFailureRollsBackSeatsAndLeavesNoConfirmedBooking`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp test: `vn.rikkei.cinemabox.BookingApiTest` (chạy xanh cùng `TuKiemTraTest` và `CustomerAndShowtimeApiTest` qua `./gradlew.bat test`).

| Tên test | Kiểm tra điều gì |
|---|---|
| `validationAndNotFoundCasesReturnExpectedErrorCodes` | Thiếu field bắt buộc, `quantity` ngoài khoảng 1..5 trả `400 VALIDATION_FAILED`; sai `customerId` hoặc `showtimeId` trả `404 NOT_FOUND`. |
| `createBookingCalculatesGoldDiscountRoundedDownAndPersists` | Khách `GOLD` giảm 5% làm tròn xuống tới đồng (`10001` còn `9500`), khách `STANDARD` giữ nguyên giá, trừ đúng `available_seats`. |
| `notEnoughSeatsReturns409AndChangesNothing` | Hết ghế trả `409 NOT_ENOUGH_SEATS`, số ghế và bảng `bookings` giữ nguyên. |
| `paymentFailureRollsBackSeatsAndLeavesNoConfirmedBooking` | Thanh toán vượt 1.000.000 đ trả `402 PAYMENT_FAILED`, hoàn tác dữ liệu, không tạo vé `CONFIRMED`. |
| `cancelConfirmedBookingRestoresSeatsAndRejectsInvalidStateOrNotFound` | `POST /api/bookings/{id}/cancel` chuyển vé sang `CANCELLED`, trả lại ghế, trả `200`; huỷ lần 2 trả `409 INVALID_STATE`; sai id trả `404 NOT_FOUND`. |
| `concurrentBookingsNeverOversellAndPreserveSeatInvariants` | 20 luồng đặt cùng lúc suất 10 ghế (mỗi lần 2 ghế): đúng 5 đơn `201`, 15 đơn `409 NOT_ENOUGH_SEATS`, `available_seats = 0`, tổng ghế bán + còn lại = 10. |
| `concurrentMixedSuccessAndPaymentFailureReturnCorrectCodesAndKeepValidSeatsAvailable` | Gửi song song 3 request lỗi thanh toán và 3 request hợp lệ: trả đúng 3 mã `402`, 3 mã `201`, `available_seats` giảm đúng phần vé thành công. |
| `databaseConstraintPreventsNegativeAvailableSeats` | Thử cập nhật thẳng `available_seats = -1` trong SQL, DB chặn lại bằng `DataIntegrityViolationException`. |

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Khi nhiều người đặt cùng suất chiếu mà `FakePaymentGateway` mất ~80 ms và có thể ném `PaymentFailedException`, nên dùng optimistic lock, trừ ghế trước rồi bù, hay giữ khoá? | Đưa 2 lựa chọn: optimistic lock kèm retry, hoặc khoá theo `showtimeId` (`ReentrantLock` + `PESSIMISTIC_WRITE`) quanh transaction. | Bỏ cách trừ ghế tạm trước khi `charge` vì lúc luồng lỗi chưa kịp bù, luồng hợp lệ song song có thể bị trả `409 NOT_ENOUGH_SEATS` oan. Giữ cách khoá `ReentrantLock(true)` theo `showtimeId` bọc `TransactionTemplate` và chỉ trừ ghế sau khi `charge` xong; kiểm chứng bằng `concurrentMixedSuccessAndPaymentFailureReturnCorrectCodesAndKeepValidSeatsAvailable`. |
| 2 | Cách tính giảm 5% hạng `GOLD` làm tròn xuống tới đồng cho an toàn và viết ràng buộc `available_seats >= 0` trong `schema.sql` trên H2 `MODE=MySQL`. | Dùng `BigDecimal` nhân `95` rồi `divideToIntegralValue(100)` thay cho `double`, và thêm `CONSTRAINT ... CHECK (available_seats >= 0)` ở bảng `showtimes`. | Giữ cả hai vì không sai số làm tròn và đúng quy định không đổi bảng/cột của `schema.sql`. Đã kiểm chứng qua `createBookingCalculatesGoldDiscountRoundedDownAndPersists` và `databaseConstraintPreventsNegativeAvailableSeats`. |
| 3 | Tách mã `409` thành `NOT_ENOUGH_SEATS` và `INVALID_STATE` mà không phá `ConflictException` cũ, đồng thời viết test đồng thời không đụng seed data. | Tạo exception riêng cho từng loại 409 trong `GlobalExceptionHandler`; dùng `TestRestTemplate` trên `RANDOM_PORT`, tạo `Showtime` riêng cho test rồi xoá ở `@AfterEach` thay vì gắn `@Transactional`. | Giữ toàn bộ vì `@Transactional` trên lớp test khiến các luồng con không thấy dữ liệu và không kiểm tra được rollback thật; kiểm chứng bằng `./gradlew.bat test` chạy xanh 13/13 test. |
