package com.flipkart.inventory.dto;

import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;

import java.time.Instant;
import java.util.List;

public record ReservationResponse(
        String reservationId,
        String userId,
        String warehouseId,
        ReservationStatus status,
        Instant expiresAt,
        List<ReservationItem> items
) {
}
