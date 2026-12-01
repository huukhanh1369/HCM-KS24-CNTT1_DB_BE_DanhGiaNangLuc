package vn.rikkei.cinemabox.booking;

import java.math.BigDecimal;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.rikkei.cinemabox.common.InvalidStateException;
import vn.rikkei.cinemabox.common.NotEnoughSeatsException;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.payment.PaymentGateway;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@Service
public class BookingService {

    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String LEVEL_GOLD = "GOLD";

    private final BookingRepository bookingRepository;
    private final CustomerRepository customerRepository;
    private final ShowtimeRepository showtimeRepository;
    private final PaymentGateway paymentGateway;
    private final TransactionTemplate transactionTemplate;
    private final ConcurrentHashMap<Long, ReentrantLock> showtimeLocks = new ConcurrentHashMap<>();

    public BookingService(
            BookingRepository bookingRepository,
            CustomerRepository customerRepository,
            ShowtimeRepository showtimeRepository,
            PaymentGateway paymentGateway,
            PlatformTransactionManager transactionManager) {
        this.bookingRepository = bookingRepository;
        this.customerRepository = customerRepository;
        this.showtimeRepository = showtimeRepository;
        this.paymentGateway = paymentGateway;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BookingResponse create(BookingRequest request) {
        ReentrantLock lock = lockForShowtime(request.showtimeId());
        lock.lock();
        try {
            return transactionTemplate.execute(status -> doCreate(request));
        } finally {
            lock.unlock();
        }
    }

    public BookingResponse cancel(Long bookingId) {
        Long showtimeId = bookingRepository.findShowtimeIdById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn đặt vé id=" + bookingId));

        ReentrantLock lock = lockForShowtime(showtimeId);
        lock.lock();
        try {
            return transactionTemplate.execute(status -> doCancel(bookingId, showtimeId));
        } finally {
            lock.unlock();
        }
    }

    private BookingResponse doCreate(BookingRequest request) {
        Customer customer = customerRepository.findById(request.customerId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy khách hàng id=" + request.customerId()));

        Showtime showtime = showtimeRepository.findByIdForUpdate(request.showtimeId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy suất chiếu id=" + request.showtimeId()));

        int quantity = request.quantity();
        if (showtime.getAvailableSeats() < quantity) {
            throw new NotEnoughSeatsException("Suất chiếu không còn đủ ghế");
        }

        long totalAmount = calculateTotalAmount(showtime.getPrice(), quantity, customer.getMemberLevel());
        String paymentRef = paymentGateway.charge(customer.getId(), totalAmount);

        showtime.setAvailableSeats(showtime.getAvailableSeats() - quantity);
        showtimeRepository.save(showtime);

        Booking booking = new Booking();
        booking.setCustomer(customer);
        booking.setShowtime(showtime);
        booking.setQuantity(quantity);
        booking.setTotalAmount(totalAmount);
        booking.setStatus(STATUS_CONFIRMED);
        booking.setPaymentRef(paymentRef);

        Booking saved = bookingRepository.save(booking);
        return BookingResponse.from(saved);
    }

    private BookingResponse doCancel(Long bookingId, Long showtimeId) {
        Showtime showtime = showtimeRepository.findByIdForUpdate(showtimeId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy suất chiếu id=" + showtimeId));

        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy đơn đặt vé id=" + bookingId));

        if (!STATUS_CONFIRMED.equals(booking.getStatus())) {
            throw new InvalidStateException("Chỉ có thể huỷ vé đang ở trạng thái CONFIRMED");
        }

        booking.setStatus(STATUS_CANCELLED);
        showtime.setAvailableSeats(showtime.getAvailableSeats() + booking.getQuantity());

        showtimeRepository.save(showtime);
        Booking saved = bookingRepository.save(booking);
        return BookingResponse.from(saved);
    }

    private ReentrantLock lockForShowtime(Long showtimeId) {
        return showtimeLocks.computeIfAbsent(showtimeId, id -> new ReentrantLock(true));
    }

    private long calculateTotalAmount(long price, int quantity, String memberLevel) {
        BigDecimal total = BigDecimal.valueOf(price).multiply(BigDecimal.valueOf(quantity));
        if (LEVEL_GOLD.equals(memberLevel)) {
            total = total.multiply(BigDecimal.valueOf(95))
                    .divideToIntegralValue(BigDecimal.valueOf(100));
        }
        return total.longValueExact();
    }
}
