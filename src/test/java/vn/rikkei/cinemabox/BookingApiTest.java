package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.booking.BookingRequest;
import vn.rikkei.cinemabox.booking.BookingResponse;
import vn.rikkei.cinemabox.common.ApiError;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingApiTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdShowtimeIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long showtimeId : createdShowtimeIds) {
            jdbcTemplate.update("DELETE FROM bookings WHERE showtime_id = ?", showtimeId);
            jdbcTemplate.update("DELETE FROM showtimes WHERE id = ?", showtimeId);
        }
        createdShowtimeIds.clear();
    }

    private Showtime createTestShowtime(long price, int availableSeats) {
        Showtime showtime = new Showtime();
        showtime.setMovie(movieRepository.findById(3L).orElseThrow());
        showtime.setRoom(roomRepository.findById(1L).orElseThrow());
        showtime.setStartTime(LocalDateTime.of(2026, 12, 10, 18, 0));
        showtime.setPrice(price);
        showtime.setAvailableSeats(availableSeats);
        Showtime saved = showtimeRepository.save(showtime);
        createdShowtimeIds.add(saved.getId());
        return saved;
    }

    @Test
    void validationAndNotFoundCasesReturnExpectedErrorCodes() {
        ResponseEntity<ApiError> missingFields = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(null, null, null), ApiError.class);
        assertThat(missingFields.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missingFields.getBody()).isNotNull();
        assertThat(missingFields.getBody().error()).isEqualTo("VALIDATION_FAILED");
        assertThat(missingFields.getBody().details())
                .extracting(ApiError.FieldViolation::field)
                .containsExactlyInAnyOrder("customerId", "showtimeId", "quantity");

        ResponseEntity<ApiError> invalidQuantity = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(1L, 1L, 6), ApiError.class);
        assertThat(invalidQuantity.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalidQuantity.getBody()).isNotNull();
        assertThat(invalidQuantity.getBody().error()).isEqualTo("VALIDATION_FAILED");

        ResponseEntity<ApiError> zeroQuantity = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(1L, 1L, 0), ApiError.class);
        assertThat(zeroQuantity.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(zeroQuantity.getBody()).isNotNull();
        assertThat(zeroQuantity.getBody().error()).isEqualTo("VALIDATION_FAILED");

        ResponseEntity<ApiError> unknownCustomer = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(99999L, 1L, 1), ApiError.class);
        assertThat(unknownCustomer.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknownCustomer.getBody()).isNotNull();
        assertThat(unknownCustomer.getBody().error()).isEqualTo("NOT_FOUND");

        ResponseEntity<ApiError> unknownShowtime = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(1L, 99999L, 1), ApiError.class);
        assertThat(unknownShowtime.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknownShowtime.getBody()).isNotNull();
        assertThat(unknownShowtime.getBody().error()).isEqualTo("NOT_FOUND");
    }

    @Test
    void createBookingCalculatesGoldDiscountRoundedDownAndDeductsSeats() {
        Showtime showtime = createTestShowtime(10001L, 10);

        ResponseEntity<BookingResponse> goldRes = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(1L, showtime.getId(), 1), BookingResponse.class);
        assertThat(goldRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        BookingResponse goldBody = goldRes.getBody();
        assertThat(goldBody).isNotNull();
        assertThat(goldBody.id()).isNotNull();
        assertThat(goldBody.customerId()).isEqualTo(1L);
        assertThat(goldBody.showtimeId()).isEqualTo(showtime.getId());
        assertThat(goldBody.quantity()).isEqualTo(1);
        assertThat(goldBody.totalAmount()).isEqualTo(9500L);
        assertThat(goldBody.status()).isEqualTo("CONFIRMED");
        assertThat(goldBody.paymentRef()).startsWith("PAY-");
        assertThat(goldBody.createdAt()).isNotNull();

        ResponseEntity<BookingResponse> standardRes = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(2L, showtime.getId(), 2), BookingResponse.class);
        assertThat(standardRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(standardRes.getBody()).isNotNull();
        assertThat(standardRes.getBody().totalAmount()).isEqualTo(20002L);

        Showtime updated = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(updated.getAvailableSeats()).isEqualTo(7);
    }

    @Test
    void notEnoughSeatsReturns409AndChangesNothing() {
        Showtime showtime = createTestShowtime(80000L, 2);

        ResponseEntity<ApiError> res = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(2L, showtime.getId(), 3), ApiError.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().error()).isEqualTo("NOT_ENOUGH_SEATS");

        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(after.getAvailableSeats()).isEqualTo(2);
        Integer bookingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ?", Integer.class, showtime.getId());
        assertThat(bookingCount).isZero();
    }

    @Test
    void paymentFailureRollsBackSeatsAndLeavesNoConfirmedBooking() {
        Showtime showtime = createTestShowtime(250000L, 10);

        // 5 * 250000 = 1,250,000 > 1,000,000 -> FakePaymentGateway throws PaymentFailedException
        ResponseEntity<ApiError> res = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(2L, showtime.getId(), 5), ApiError.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().error()).isEqualTo("PAYMENT_FAILED");

        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(after.getAvailableSeats()).isEqualTo(10);

        Integer confirmedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtime.getId());
        assertThat(confirmedCount).isZero();
    }

    @Test
    void cancelConfirmedBookingRestoresSeatsAndRejectsInvalidStateOrNotFound() {
        Showtime showtime = createTestShowtime(80000L, 10);

        ResponseEntity<BookingResponse> created = restTemplate.postForEntity(
                "/api/bookings", new BookingRequest(2L, showtime.getId(), 3), BookingResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        BookingResponse booked = created.getBody();
        assertThat(booked).isNotNull();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<BookingResponse> cancelled = restTemplate.postForEntity(
                "/api/bookings/" + booked.id() + "/cancel", new HttpEntity<>(headers), BookingResponse.class);

        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody()).isNotNull();
        assertThat(cancelled.getBody().id()).isEqualTo(booked.id());
        assertThat(cancelled.getBody().status()).isEqualTo("CANCELLED");
        assertThat(cancelled.getBody().paymentRef()).isEqualTo(booked.paymentRef());
        assertThat(cancelled.getBody().quantity()).isEqualTo(3);

        Showtime restored = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(restored.getAvailableSeats()).isEqualTo(10);

        ResponseEntity<ApiError> cancelAgain = restTemplate.postForEntity(
                "/api/bookings/" + booked.id() + "/cancel", new HttpEntity<>(headers), ApiError.class);
        assertThat(cancelAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(cancelAgain.getBody()).isNotNull();
        assertThat(cancelAgain.getBody().error()).isEqualTo("INVALID_STATE");

        ResponseEntity<ApiError> missing = restTemplate.postForEntity(
                "/api/bookings/999999/cancel", new HttpEntity<>(headers), ApiError.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody()).isNotNull();
        assertThat(missing.getBody().error()).isEqualTo("NOT_FOUND");
    }

    @Test
    void concurrentBookingsNeverOversellAndPreserveSeatInvariants() throws Exception {
        int initialSeats = 10;
        Showtime showtime = createTestShowtime(80000L, initialSeats);

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit((Callable<ResponseEntity<String>>) () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return restTemplate.postForEntity(
                        "/api/bookings", new BookingRequest(2L, showtime.getId(), 2), String.class);
            }));
        }

        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        int createdCount = 0;
        int conflictCount = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> res = f.get(20, TimeUnit.SECONDS);
            if (res.getStatusCode() == HttpStatus.CREATED) {
                createdCount++;
            } else if (res.getStatusCode() == HttpStatus.CONFLICT) {
                assertThat(res.getBody()).contains("NOT_ENOUGH_SEATS");
                conflictCount++;
            } else {
                throw new AssertionError("Unexpected status: " + res.getStatusCode() + " body=" + res.getBody());
            }
        }
        pool.shutdown();

        assertThat(createdCount).isEqualTo(5);
        assertThat(conflictCount).isEqualTo(15);

        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(after.getAvailableSeats()).isEqualTo(0);

        List<Booking> confirmed = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(showtime.getId()) && "CONFIRMED".equals(b.getStatus()))
                .toList();
        int soldSeats = confirmed.stream().mapToInt(Booking::getQuantity).sum();
        assertThat(soldSeats).isEqualTo(10);
        assertThat(after.getAvailableSeats() + soldSeats).isEqualTo(initialSeats);
        assertThat(confirmed).allSatisfy(b -> assertThat(b.getPaymentRef()).isNotBlank());
    }

    @Test
    void concurrentMixedSuccessAndPaymentFailureReturnCorrectCodesAndKeepValidSeatsAvailable() throws Exception {
        int initialSeats = 15;
        Showtime showtime = createTestShowtime(250000L, initialSeats);

        int successRequests = 3;
        int failPaymentRequests = 3;
        int totalRequests = successRequests + failPaymentRequests;

        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < totalRequests; i++) {
            int qty = (i % 2 == 0) ? 5 : 2;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return restTemplate.postForEntity(
                        "/api/bookings", new BookingRequest(2L, showtime.getId(), qty), String.class);
            }));
        }

        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        int createdCount = 0;
        int paymentFailedCount = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> res = f.get(20, TimeUnit.SECONDS);
            if (res.getStatusCode() == HttpStatus.CREATED) {
                createdCount++;
            } else if (res.getStatusCode() == HttpStatus.PAYMENT_REQUIRED) {
                assertThat(res.getBody()).contains("PAYMENT_FAILED");
                paymentFailedCount++;
            } else {
                throw new AssertionError("Unexpected status: " + res.getStatusCode() + " body=" + res.getBody());
            }
        }
        pool.shutdown();

        assertThat(createdCount).isEqualTo(3);
        assertThat(paymentFailedCount).isEqualTo(3);

        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(after.getAvailableSeats()).isEqualTo(9);

        Integer soldSeats = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtime.getId());
        assertThat(soldSeats).isEqualTo(6);
        assertThat(after.getAvailableSeats() + soldSeats).isEqualTo(initialSeats);
    }

    @Test
    void databaseConstraintPreventsNegativeAvailableSeats() {
        Showtime showtime = createTestShowtime(80000L, 1);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE showtimes SET available_seats = -1 WHERE id = ?", showtime.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
