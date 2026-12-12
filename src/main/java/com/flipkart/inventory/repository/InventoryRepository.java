package com.flipkart.inventory.repository;

import com.flipkart.inventory.model.InventoryRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class InventoryRepository {

    private final JdbcTemplate jdbcTemplate;

    public InventoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<InventoryRow> findByWarehouseAndItem(String warehouseId, String itemId) {
        String sql = """
                SELECT id, warehouse_id, item_id, available_qty, reserved_qty
                FROM inventory
                WHERE warehouse_id = ? AND item_id = ?
                """;
        List<InventoryRow> rows = jdbcTemplate.query(sql, (rs, rowNum) -> new InventoryRow(
                rs.getLong("id"),
                rs.getString("warehouse_id"),
                rs.getString("item_id"),
                rs.getInt("available_qty"),
                rs.getInt("reserved_qty")
        ), warehouseId, itemId);
        return rows.stream().findFirst();
    }

    public Optional<InventoryRow> findByWarehouseAndItemForUpdate(String warehouseId, String itemId) {
        String sql = """
                SELECT id, warehouse_id, item_id, available_qty, reserved_qty
                FROM inventory
                WHERE warehouse_id = ? AND item_id = ?
                FOR UPDATE
                """;
        List<InventoryRow> rows = jdbcTemplate.query(sql, (rs, rowNum) -> new InventoryRow(
                rs.getLong("id"),
                rs.getString("warehouse_id"),
                rs.getString("item_id"),
                rs.getInt("available_qty"),
                rs.getInt("reserved_qty")
        ), warehouseId, itemId);
        return rows.stream().findFirst();
    }

    public int reserveStock(String warehouseId, String itemId, int quantity) {
        String sql = """
                UPDATE inventory
                SET available_qty = available_qty - ?,
                    reserved_qty = reserved_qty + ?
                WHERE warehouse_id = ? AND item_id = ? AND available_qty >= ?
                """;
        return jdbcTemplate.update(sql, quantity, quantity, warehouseId, itemId, quantity);
    }

    public int confirmReservedStock(String warehouseId, String itemId, int quantity) {
        String sql = """
                UPDATE inventory
                SET reserved_qty = reserved_qty - ?
                WHERE warehouse_id = ? AND item_id = ? AND reserved_qty >= ?
                """;
        return jdbcTemplate.update(sql, quantity, warehouseId, itemId, quantity);
    }

    public int releaseReservedStock(String warehouseId, String itemId, int quantity) {
        String sql = """
                UPDATE inventory
                SET available_qty = available_qty + ?,
                    reserved_qty = reserved_qty - ?
                WHERE warehouse_id = ? AND item_id = ? AND reserved_qty >= ?
                """;
        return jdbcTemplate.update(sql, quantity, quantity, warehouseId, itemId, quantity);
    }

    public void insertStock(String warehouseId, String itemId, int availableQty, int reservedQty) {
        String sql = """
                INSERT INTO inventory (warehouse_id, item_id, available_qty, reserved_qty)
                VALUES (?, ?, ?, ?)
                """;
        jdbcTemplate.update(sql, warehouseId, itemId, availableQty, reservedQty);
    }
}
