package com.flipkart.inventory;

import com.flipkart.inventory.dto.AvailabilityCheckRequest;
import com.flipkart.inventory.dto.AvailabilityCheckResponse;
import com.flipkart.inventory.dto.ItemAvailability;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.repository.InventoryRepository;
import com.flipkart.inventory.service.InventoryAvailabilityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "inventory.expiry.enabled=false"
)
@Testcontainers
class InventoryAvailabilitySlice4IntegrationTest {

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private InventoryAvailabilityService availabilityService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM reservation_items");
        jdbcTemplate.update("DELETE FROM reservations");
        jdbcTemplate.update("DELETE FROM inventory");
    }

    @Test
    void checksAvailabilityFor25ItemCartInSingleBatchedQuery() {
        List<ReservationItemRequest> cartItems = new ArrayList<>(25);
        for (int i = 1; i <= 25; i++) {
            String itemId = String.format("ITEM-%03d", i);
            inventoryRepository.insertStock("WH-1", itemId, 100, 0);
            cartItems.add(new ReservationItemRequest(itemId, 2));
        }

        ResponseEntity<AvailabilityCheckResponse> response = restTemplate.postForEntity(
                "/inventory/availability",
                new AvailabilityCheckRequest("WH-1", cartItems),
                AvailabilityCheckResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        AvailabilityCheckResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.warehouseId()).isEqualTo("WH-1");
        assertThat(body.allAvailable()).isTrue();
        assertThat(body.items()).hasSize(25);
        assertThat(body.items()).allSatisfy(item -> {
            assertThat(item.requestedQuantity()).isEqualTo(2);
            assertThat(item.availableQuantity()).isEqualTo(100);
            assertThat(item.available()).isTrue();
        });
    }

    @Test
    void marksUnavailableWhenStockInsufficientOrItemMissingAndMergesDuplicates() {
        inventoryRepository.insertStock("WH-1", "ITEM-OK", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-LOW", 3, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-DUP", 5, 0);

        AvailabilityCheckRequest request = new AvailabilityCheckRequest(
                "WH-1",
                List.of(
                        new ReservationItemRequest("ITEM-OK", 4),
                        new ReservationItemRequest("ITEM-LOW", 5),
                        new ReservationItemRequest("ITEM-MISSING", 1),
                        new ReservationItemRequest("ITEM-DUP", 3),
                        new ReservationItemRequest("ITEM-DUP", 3) // merged total = 6 > 5
                )
        );

        ResponseEntity<AvailabilityCheckResponse> response = restTemplate.postForEntity(
                "/inventory/availability",
                request,
                AvailabilityCheckResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        AvailabilityCheckResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.allAvailable()).isFalse();
        assertThat(body.items()).containsExactly(
                new ItemAvailability("ITEM-DUP", 6, 5, false),
                new ItemAvailability("ITEM-LOW", 5, 3, false),
                new ItemAvailability("ITEM-MISSING", 1, 0, false),
                new ItemAvailability("ITEM-OK", 4, 10, true)
        );
    }

    @Test
    void rejectsCartWithMoreThan25Items() {
        List<ReservationItemRequest> tooManyItems = new ArrayList<>(26);
        for (int i = 1; i <= 26; i++) {
            tooManyItems.add(new ReservationItemRequest("ITEM-" + i, 1));
        }

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/inventory/availability",
                new AvailabilityCheckRequest("WH-1", tooManyItems),
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void explainShowsCompositeCoveringIndexUsage() {
        seedInventoryRows(5, 1000);

        List<String> itemIds = new ArrayList<>(25);
        for (int i = 1; i <= 25; i++) {
            itemIds.add(String.format("ITEM-%04d", i * 30));
        }

        String placeholders = String.join(", ", Collections.nCopies(itemIds.size(), "?"));
        String explainSql = """
                EXPLAIN SELECT item_id, available_qty
                FROM inventory
                WHERE warehouse_id = ? AND item_id IN (%s)
                """.formatted(placeholders);

        Object[] params = new Object[itemIds.size() + 1];
        params[0] = "WH-3";
        for (int i = 0; i < itemIds.size(); i++) {
            params[i + 1] = itemIds.get(i);
        }

        List<Map<String, Object>> explainRows = jdbcTemplate.queryForList(explainSql, params);
        assertThat(explainRows).hasSize(1);

        Map<String, Object> row = explainRows.get(0);
        System.out.println("=== SLICE 4 EXPLAIN OUTPUT ===");
        row.forEach((k, v) -> System.out.println(k + " = " + v));

        String accessType = getStringCaseInsensitive(row, "type");
        String chosenKey = getStringCaseInsensitive(row, "key");
        String extra = getStringCaseInsensitive(row, "extra");
        long scannedRows = getLongCaseInsensitive(row, "rows");

        assertThat(accessType).isEqualTo("range");
        assertThat(chosenKey).isEqualTo("idx_inventory_warehouse_item_available");
        assertThat(extra).contains("Using index");
        assertThat(scannedRows).isLessThanOrEqualTo(25L);
    }

    @Test
    void comparesLatencyBeforeAndAfterOptimization() {
        seedInventoryRows(5, 1000);

        List<ReservationItemRequest> cartItems = new ArrayList<>(25);
        for (int i = 1; i <= 25; i++) {
            cartItems.add(new ReservationItemRequest(String.format("ITEM-%04d", i * 30), 2));
        }
        AvailabilityCheckRequest request = new AvailabilityCheckRequest("WH-3", cartItems);

        AvailabilityCheckResponse beforeCheck = availabilityService.checkAvailabilityNaiveNPlusOne(request);
        AvailabilityCheckResponse afterCheck = availabilityService.checkAvailability(request);
        assertThat(afterCheck).isEqualTo(beforeCheck);

        int warmupIterations = 20;
        int measuredIterations = 100;

        for (int i = 0; i < warmupIterations; i++) {
            availabilityService.checkAvailabilityNaiveNPlusOne(request);
            availabilityService.checkAvailability(request);
        }

        LatencyStats beforeStats = measureLatency(
                measuredIterations,
                () -> availabilityService.checkAvailabilityNaiveNPlusOne(request)
        );
        LatencyStats afterStats = measureLatency(
                measuredIterations,
                () -> availabilityService.checkAvailability(request)
        );

        double meanImprovementPct = ((beforeStats.meanMs() - afterStats.meanMs()) / beforeStats.meanMs()) * 100.0;
        double p95ImprovementPct = ((beforeStats.p95Ms() - afterStats.p95Ms()) / beforeStats.p95Ms()) * 100.0;

        System.out.println("=== SLICE 4 LATENCY COMPARISON (25-item cart, 5,000 inventory rows, 100 iterations) ===");
        System.out.printf("Before (N+1, 25 queries/cart)           -> Mean: %6.2f ms | P50: %6.2f ms | P95: %6.2f ms | P99: %6.2f ms%n",
                beforeStats.meanMs(), beforeStats.p50Ms(), beforeStats.p95Ms(), beforeStats.p99Ms());
        System.out.printf("After  (Batched IN + Covering Index, 1) -> Mean: %6.2f ms | P50: %6.2f ms | P95: %6.2f ms | P99: %6.2f ms%n",
                afterStats.meanMs(), afterStats.p50Ms(), afterStats.p95Ms(), afterStats.p99Ms());
        System.out.printf("Improvement                             -> Mean: %5.1f%% faster | P95: %5.1f%% faster%n",
                meanImprovementPct, p95ImprovementPct);

        assertThat(afterStats.meanMs()).isLessThan(beforeStats.meanMs());
        assertThat(afterStats.p95Ms()).isLessThan(beforeStats.p95Ms());
    }

    private void seedInventoryRows(int warehouses, int itemsPerWarehouse) {
        int chunkSize = 500;
        StringBuilder sql = new StringBuilder("INSERT INTO inventory (warehouse_id, item_id, available_qty, reserved_qty) VALUES ");
        List<Object> params = new ArrayList<>(chunkSize * 4);
        int count = 0;

        for (int w = 1; w <= warehouses; w++) {
            String warehouseId = "WH-" + w;
            for (int i = 1; i <= itemsPerWarehouse; i++) {
                if (count > 0) {
                    sql.append(", ");
                }
                sql.append("(?, ?, ?, ?)");
                params.add(warehouseId);
                params.add(String.format("ITEM-%04d", i));
                params.add(50);
                params.add(0);
                count++;

                if (count == chunkSize) {
                    jdbcTemplate.update(sql.toString(), params.toArray());
                    sql = new StringBuilder("INSERT INTO inventory (warehouse_id, item_id, available_qty, reserved_qty) VALUES ");
                    params.clear();
                    count = 0;
                }
            }
        }
        if (count > 0) {
            jdbcTemplate.update(sql.toString(), params.toArray());
        }

        jdbcTemplate.execute("ANALYZE TABLE inventory");
    }

    private LatencyStats measureLatency(int iterations, Supplier<?> action) {
        List<Double> samplesMs = new ArrayList<>(iterations);
        double totalMs = 0.0;

        for (int i = 0; i < iterations; i++) {
            long start = System.nanoTime();
            action.get();
            long elapsedNanos = System.nanoTime() - start;
            double ms = elapsedNanos / 1_000_000.0;
            samplesMs.add(ms);
            totalMs += ms;
        }

        Collections.sort(samplesMs);
        double mean = totalMs / iterations;
        double p50 = percentile(samplesMs, 0.50);
        double p95 = percentile(samplesMs, 0.95);
        double p99 = percentile(samplesMs, 0.99);
        return new LatencyStats(mean, p50, p95, p99);
    }

    private double percentile(List<Double> sortedSamples, double p) {
        int index = (int) Math.ceil(p * sortedSamples.size()) - 1;
        int clamped = Math.max(0, Math.min(index, sortedSamples.size() - 1));
        return sortedSamples.get(clamped);
    }

    private String getStringCaseInsensitive(Map<String, Object> row, String targetKey) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(targetKey)) {
                return entry.getValue() == null ? "" : entry.getValue().toString();
            }
        }
        return "";
    }

    private long getLongCaseInsensitive(Map<String, Object> row, String targetKey) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(targetKey) && entry.getValue() instanceof Number number) {
                return number.longValue();
            }
        }
        return -1L;
    }

    private record LatencyStats(double meanMs, double p50Ms, double p95Ms, double p99Ms) {
    }
}
