CREATE INDEX idx_inventory_warehouse_item_available
    ON inventory (warehouse_id, item_id, available_qty);
