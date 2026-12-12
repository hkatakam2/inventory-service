package com.flipkart.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record ReservationItemRequest(
        @NotBlank String itemId,
        @Min(1) int quantity
) {
}
