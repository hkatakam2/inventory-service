package com.flipkart.inventory.service;

import com.flipkart.inventory.dto.AvailabilityCheckRequest;
import com.flipkart.inventory.dto.AvailabilityCheckResponse;
import com.flipkart.inventory.dto.ItemAvailability;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.model.InventoryRow;
import com.flipkart.inventory.repository.InventoryRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
public class InventoryAvailabilityService {

    private final InventoryRepository inventoryRepository;

    public InventoryAvailabilityService(InventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    /**
     * Checks cart availability using a single batched SQL query backed by a composite covering index.
     */
    public AvailabilityCheckResponse checkAvailability(AvailabilityCheckRequest request) {
        Map<String, Integer> requestedByItem = canonicalizeItems(request.items());
        Map<String, Integer> availableByItem = inventoryRepository.findAvailableQuantitiesBatch(
                request.warehouseId(),
                requestedByItem.keySet()
        );
        return buildResponse(request.warehouseId(), requestedByItem, availableByItem);
    }

    /**
     * Pre-optimization N+1 baseline (1 query per item) used for before/after latency comparison.
     */
    public AvailabilityCheckResponse checkAvailabilityNaiveNPlusOne(AvailabilityCheckRequest request) {
        Map<String, Integer> requestedByItem = canonicalizeItems(request.items());
        List<ItemAvailability> results = new ArrayList<>(requestedByItem.size());

        for (Map.Entry<String, Integer> entry : requestedByItem.entrySet()) {
            String itemId = entry.getKey();
            int requestedQty = entry.getValue();
            int availableQty = inventoryRepository.findByWarehouseAndItem(request.warehouseId(), itemId)
                    .map(InventoryRow::availableQty)
                    .orElse(0);
            results.add(new ItemAvailability(itemId, requestedQty, availableQty, availableQty >= requestedQty));
        }

        boolean allAvailable = results.stream().allMatch(ItemAvailability::available);
        return new AvailabilityCheckResponse(request.warehouseId(), allAvailable, results);
    }

    private Map<String, Integer> canonicalizeItems(List<ReservationItemRequest> items) {
        Map<String, Integer> requestedByItem = new TreeMap<>();
        for (ReservationItemRequest item : items) {
            requestedByItem.merge(item.itemId(), item.quantity(), Integer::sum);
        }
        return requestedByItem;
    }

    private AvailabilityCheckResponse buildResponse(String warehouseId,
                                                    Map<String, Integer> requestedByItem,
                                                    Map<String, Integer> availableByItem) {
        List<ItemAvailability> results = new ArrayList<>(requestedByItem.size());
        for (Map.Entry<String, Integer> entry : requestedByItem.entrySet()) {
            String itemId = entry.getKey();
            int requestedQty = entry.getValue();
            int availableQty = availableByItem.getOrDefault(itemId, 0);
            results.add(new ItemAvailability(itemId, requestedQty, availableQty, availableQty >= requestedQty));
        }
        boolean allAvailable = results.stream().allMatch(ItemAvailability::available);
        return new AvailabilityCheckResponse(warehouseId, allAvailable, results);
    }
}
