package com.flipkart.inventory.controller;

import com.flipkart.inventory.dto.AvailabilityCheckRequest;
import com.flipkart.inventory.dto.AvailabilityCheckResponse;
import com.flipkart.inventory.service.InventoryAvailabilityService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/inventory")
public class InventoryController {

    private final InventoryAvailabilityService availabilityService;

    public InventoryController(InventoryAvailabilityService availabilityService) {
        this.availabilityService = availabilityService;
    }

    @PostMapping("/availability")
    public AvailabilityCheckResponse checkAvailability(@Valid @RequestBody AvailabilityCheckRequest request) {
        return availabilityService.checkAvailability(request);
    }
}
