-- F3. Phòng có nhiều suất chiếu (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
SELECT r.name AS room_name,
       COUNT(*) AS so_suat,
       SUM(s.available_seats) AS tong_ghe_trong
FROM showtimes s
JOIN rooms r ON s.room_id = r.id
GROUP BY r.id, r.name
HAVING COUNT(*) >= 3
ORDER BY so_suat DESC, room_name ASC;
