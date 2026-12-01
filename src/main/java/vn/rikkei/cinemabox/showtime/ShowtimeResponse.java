package vn.rikkei.cinemabox.showtime;

import java.time.LocalDateTime;

public record ShowtimeResponse(
        Long id,
        String roomName,
        LocalDateTime startTime,
        Long price,
        Integer availableSeats) {
}
