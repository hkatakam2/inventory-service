package com.flipkart.inventory.dto;

import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;

import java.util.List;

public record ReservationResponse(
        String reservationId,
        String userId,
        String warehouseId,
        ReservationStatus status,
        List<ReservationItem> items
) {
}
