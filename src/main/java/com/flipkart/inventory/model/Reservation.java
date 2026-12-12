package com.flipkart.inventory.model;

import java.time.Instant;
import java.util.List;

public record Reservation(
        String id,
        String userId,
        String warehouseId,
        ReservationStatus status,
        Instant expiresAt,
        List<ReservationItem> items
) {
}
