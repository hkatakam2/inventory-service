package com.flipkart.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record CreateReservationRequest(
        @NotBlank String userId,
        @NotBlank String warehouseId,
        @NotBlank String itemId,
        @Min(1) int quantity
) {
}
