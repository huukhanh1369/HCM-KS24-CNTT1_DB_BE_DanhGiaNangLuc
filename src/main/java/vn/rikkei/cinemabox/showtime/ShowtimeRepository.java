package vn.rikkei.cinemabox.showtime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ShowtimeRepository extends JpaRepository<Showtime, Long> {
    @Query("SELECT new vn.rikkei.cinemabox.showtime.ShowtimeResponse(" +
            "s.id, r.name, s.startTime, s.price, s.availableSeats) " +
            "FROM Showtime s JOIN s.room r " +
            "WHERE s.movie.id = :movieId ORDER BY s.startTime ASC")
    List<ShowtimeResponse> findShowtimesByMovieId(@Param("movieId") Long movieId);
}
