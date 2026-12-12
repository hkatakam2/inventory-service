package com.flipkart.inventory.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record AvailabilityCheckRequest(
        @NotBlank String warehouseId,
        @NotEmpty @Size(max = 25) @Valid List<ReservationItemRequest> items
) {
}
