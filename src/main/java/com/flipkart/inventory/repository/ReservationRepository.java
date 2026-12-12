package com.flipkart.inventory.repository;

import com.flipkart.inventory.model.Reservation;
import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ReservationRepository {

    private final JdbcTemplate jdbcTemplate;

    public ReservationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertReservation(String id, String userId, String warehouseId, ReservationStatus status) {
        String sql = """
                INSERT INTO reservations (id, user_id, warehouse_id, status)
                VALUES (?, ?, ?, ?)
                """;
        jdbcTemplate.update(sql, id, userId, warehouseId, status.name());
    }

    public void insertReservationItem(String reservationId, String itemId, int quantity) {
        String sql = """
                INSERT INTO reservation_items (reservation_id, item_id, quantity)
                VALUES (?, ?, ?)
                """;
        jdbcTemplate.update(sql, reservationId, itemId, quantity);
    }

    public Optional<Reservation> findById(String reservationId) {
        String reservationSql = """
                SELECT id, user_id, warehouse_id, status
                FROM reservations
                WHERE id = ?
                """;
        List<Reservation> headers = jdbcTemplate.query(reservationSql, (rs, rowNum) -> new Reservation(
                rs.getString("id"),
                rs.getString("user_id"),
                rs.getString("warehouse_id"),
                ReservationStatus.valueOf(rs.getString("status")),
                List.of()
        ), reservationId);

        if (headers.isEmpty()) {
            return Optional.empty();
        }

        String itemsSql = """
                SELECT item_id, quantity
                FROM reservation_items
                WHERE reservation_id = ?
                ORDER BY item_id ASC
                """;
        List<ReservationItem> items = jdbcTemplate.query(itemsSql, (rs, rowNum) -> new ReservationItem(
                rs.getString("item_id"),
                rs.getInt("quantity")
        ), reservationId);

        Reservation header = headers.getFirst();
        return Optional.of(new Reservation(
                header.id(),
                header.userId(),
                header.warehouseId(),
                header.status(),
                items
        ));
    }

    public int updateStatus(String reservationId, ReservationStatus expectedCurrentStatus, ReservationStatus newStatus) {
        String sql = """
                UPDATE reservations
                SET status = ?
                WHERE id = ? AND status = ?
                """;
        return jdbcTemplate.update(sql, newStatus.name(), reservationId, expectedCurrentStatus.name());
    }
}
