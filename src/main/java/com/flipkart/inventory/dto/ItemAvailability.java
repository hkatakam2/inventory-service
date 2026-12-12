package com.flipkart.inventory.dto;

public record ItemAvailability(
        String itemId,
        int requestedQuantity,
        int availableQuantity,
        boolean available
) {
}
