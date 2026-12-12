package com.flipkart.inventory.dto;

import java.util.List;

public record AvailabilityCheckResponse(
        String warehouseId,
        boolean allAvailable,
        List<ItemAvailability> items
) {
}
