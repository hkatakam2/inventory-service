package com.flipkart.inventory;

import com.flipkart.inventory.dto.CreateReservationRequest;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.dto.ReservationResponse;
import com.flipkart.inventory.model.InventoryRow;
import com.flipkart.inventory.model.ReservationStatus;
import com.flipkart.inventory.repository.InventoryRepository;
import com.flipkart.inventory.service.LeaseExpiryWorker;
import com.flipkart.inventory.service.ReservationService;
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

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "inventory.expiry.enabled=false",
                "spring.datasource.hikari.maximum-pool-size=25"
        }
)
@Testcontainers
class ReservationConcurrencySlice5IntegrationTest {

    private static final int CONCURRENT_THREADS = 20;
    private static final long FUTURE_TIMEOUT_SECONDS = 30;

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private LeaseExpiryWorker leaseExpiryWorker;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        clearTables();
    }

    @Test
    void flashSaleLastItemNeverOversells() throws Exception {
        inventoryRepository.insertStock("WH-1", "ITEM-FLASH", 1, 0);

        List<ResponseEntity<String>> responses = runSynchronized(CONCURRENT_THREADS, idx -> () -> {
            CreateReservationRequest request = new CreateReservationRequest(
                    "USER-" + idx,
                    "WH-1",
                    List.of(new ReservationItemRequest("ITEM-FLASH", 1))
            );
            return restTemplate.postForEntity("/reservations", request, String.class);
        });

        long createdCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CREATED)
                .count();
        long conflictCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CONFLICT)
                .count();

        assertThat(createdCount).isEqualTo(1);
        assertThat(conflictCount).isEqualTo(19);
        assertThat(createdCount + conflictCount).isEqualTo(CONCURRENT_THREADS);

        InventoryRow row = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-FLASH").orElseThrow();
        assertThat(row.availableQty()).isZero();
        assertThat(row.reservedQty()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(1);
    }

    @Test
    void highContentionLimitedMultiItemStockPreservesInvariant() throws Exception {
        inventoryRepository.insertStock("WH-1", "ITEM-HOT-1", 5, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-HOT-2", 5, 0);

        List<ResponseEntity<String>> responses = runSynchronized(CONCURRENT_THREADS, idx -> () -> {
            List<ReservationItemRequest> items = (idx % 2 == 0)
                    ? List.of(new ReservationItemRequest("ITEM-HOT-1", 1), new ReservationItemRequest("ITEM-HOT-2", 1))
                    : List.of(new ReservationItemRequest("ITEM-HOT-2", 1), new ReservationItemRequest("ITEM-HOT-1", 1));
            CreateReservationRequest request = new CreateReservationRequest("USER-" + idx, "WH-1", items);
            return restTemplate.postForEntity("/reservations", request, String.class);
        });

        long createdCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CREATED)
                .count();
        long conflictCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CONFLICT)
                .count();

        assertThat(createdCount).isEqualTo(5);
        assertThat(conflictCount).isEqualTo(15);
        assertThat(createdCount + conflictCount).isEqualTo(CONCURRENT_THREADS);

        InventoryRow hot1 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-HOT-1").orElseThrow();
        assertThat(hot1.availableQty()).isZero();
        assertThat(hot1.reservedQty()).isEqualTo(5);

        InventoryRow hot2 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-HOT-2").orElseThrow();
        assertThat(hot2.availableQty()).isZero();
        assertThat(hot2.reservedQty()).isEqualTo(5);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservation_items", Integer.class)).isEqualTo(10);
    }

    @Test
    void concurrentReverseOrderMultiItemCartsNeverDeadlock() throws Exception {
        for (int i = 1; i <= 5; i++) {
            inventoryRepository.insertStock("WH-1", "ITEM-" + i, CONCURRENT_THREADS, 0);
        }

        List<ReservationItemRequest> forwardOrder = List.of(
                new ReservationItemRequest("ITEM-1", 1),
                new ReservationItemRequest("ITEM-2", 1),
                new ReservationItemRequest("ITEM-3", 1),
                new ReservationItemRequest("ITEM-4", 1),
                new ReservationItemRequest("ITEM-5", 1)
        );
        List<ReservationItemRequest> reverseOrder = List.of(
                new ReservationItemRequest("ITEM-5", 1),
                new ReservationItemRequest("ITEM-4", 1),
                new ReservationItemRequest("ITEM-3", 1),
                new ReservationItemRequest("ITEM-2", 1),
                new ReservationItemRequest("ITEM-1", 1)
        );

        List<ResponseEntity<String>> responses = runSynchronized(CONCURRENT_THREADS, idx -> () -> {
            List<ReservationItemRequest> items = (idx % 2 == 0) ? forwardOrder : reverseOrder;
            CreateReservationRequest request = new CreateReservationRequest("USER-" + idx, "WH-1", items);
            return restTemplate.postForEntity("/reservations", request, String.class);
        });

        assertThat(responses)
                .hasSize(CONCURRENT_THREADS)
                .allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED));

        for (int i = 1; i <= 5; i++) {
            InventoryRow row = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-" + i).orElseThrow();
            assertThat(row.availableQty()).isZero();
            assertThat(row.reservedQty()).isEqualTo(CONCURRENT_THREADS);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class))
                .isEqualTo(CONCURRENT_THREADS);
    }

    @Test
    void concurrentConfirmAndLeaseExpiryRaceHasSingleWinnerAndExactStock() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(3)) {
            for (int round = 0; round < 10; round++) {
                clearTables();
                inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);
                inventoryRepository.insertStock("WH-1", "ITEM-2", 10, 0);

                ReservationResponse held = restTemplate.postForEntity(
                        "/reservations",
                        new CreateReservationRequest(
                                "USER-" + round,
                                "WH-1",
                                List.of(
                                        new ReservationItemRequest("ITEM-1", 2),
                                        new ReservationItemRequest("ITEM-2", 3)
                                )
                        ),
                        ReservationResponse.class
                ).getBody();
                assertThat(held).isNotNull();
                backdateExpiry(held.reservationId(), 60);

                CountDownLatch ready = new CountDownLatch(3);
                CountDownLatch startGun = new CountDownLatch(1);

                Future<ResponseEntity<String>> confirmFuture = executor.submit(() -> {
                    ready.countDown();
                    startGun.await();
                    return restTemplate.postForEntity(
                            "/reservations/{id}/confirm", null, String.class, held.reservationId()
                    );
                });
                Future<Integer> workerFuture = executor.submit(() -> {
                    ready.countDown();
                    startGun.await();
                    return leaseExpiryWorker.releaseExpiredReservations();
                });
                Future<Boolean> directExpireFuture = executor.submit(() -> {
                    ready.countDown();
                    startGun.await();
                    return reservationService.expireReservation(held.reservationId());
                });

                ready.await();
                startGun.countDown();

                ResponseEntity<String> confirmResp = confirmFuture.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                int workerExpiredCount = workerFuture.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                boolean directExpired = directExpireFuture.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                boolean confirmWon = confirmResp.getStatusCode() == HttpStatus.OK;
                int winners = (confirmWon ? 1 : 0) + workerExpiredCount + (directExpired ? 1 : 0);
                assertThat(winners).isEqualTo(1);

                ReservationResponse finalState = restTemplate.getForEntity(
                        "/reservations/{id}", ReservationResponse.class, held.reservationId()
                ).getBody();
                assertThat(finalState).isNotNull();

                InventoryRow item1 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
                InventoryRow item2 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-2").orElseThrow();
                assertThat(item1.reservedQty()).isZero();
                assertThat(item2.reservedQty()).isZero();

                if (confirmWon) {
                    assertThat(finalState.status()).isEqualTo(ReservationStatus.CONFIRMED);
                    assertThat(item1.availableQty()).isEqualTo(8);
                    assertThat(item2.availableQty()).isEqualTo(7);
                } else {
                    assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(finalState.status()).isEqualTo(ReservationStatus.EXPIRED);
                    assertThat(item1.availableQty()).isEqualTo(10);
                    assertThat(item2.availableQty()).isEqualTo(10);
                }
            }
        }
    }

    private <T> List<T> runSynchronized(int threads, java.util.function.IntFunction<Callable<T>> taskFactory) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch startGun = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>(threads);

            for (int i = 0; i < threads; i++) {
                Callable<T> task = taskFactory.apply(i);
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    startGun.await();
                    return task.call();
                }));
            }

            ready.await();
            startGun.countDown();

            List<T> results = new ArrayList<>(threads);
            for (Future<T> future : futures) {
                results.add(future.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private void clearTables() {
        jdbcTemplate.update("DELETE FROM reservation_items");
        jdbcTemplate.update("DELETE FROM reservations");
        jdbcTemplate.update("DELETE FROM inventory");
    }

    private void backdateExpiry(String reservationId, long secondsAgo) {
        jdbcTemplate.update(
                "UPDATE reservations SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(secondsAgo)),
                reservationId
        );
    }
}
