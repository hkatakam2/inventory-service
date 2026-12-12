package com.flipkart.inventory.event;

import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;

import java.time.Instant;
import java.util.List;

public record ReservationEvent(
        ReservationEventType eventType,
        String reservationId,
        String userId,
        String warehouseId,
        ReservationStatus status,
        List<ReservationItem> items,
        Instant occurredAt
) {
}
