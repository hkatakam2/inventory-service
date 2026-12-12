package com.flipkart.inventory.model;

public record InventoryRow(
        Long id,
        String warehouseId,
        String itemId,
        int availableQty,
        int reservedQty
) {
}
