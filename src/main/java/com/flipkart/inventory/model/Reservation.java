package com.flipkart.inventory.model;

import java.util.List;

public record Reservation(
        String id,
        String userId,
        String warehouseId,
        ReservationStatus status,
        List<ReservationItem> items
) {
}
