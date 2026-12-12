package com.flipkart.inventory;

import com.flipkart.inventory.dto.CreateReservationRequest;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.dto.ReservationResponse;
import com.flipkart.inventory.event.ReservationEvent;
import com.flipkart.inventory.event.ReservationEventPublisher;
import com.flipkart.inventory.event.ReservationEventType;
import com.flipkart.inventory.model.InventoryRow;
import com.flipkart.inventory.model.ReservationStatus;
import com.flipkart.inventory.repository.InventoryRepository;
import com.flipkart.inventory.service.LeaseExpiryWorker;
import com.flipkart.inventory.service.ReservationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "inventory.expiry.enabled=false"
)
@Testcontainers
class ReservationSlice3IntegrationTest {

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

    @MockitoSpyBean
    private ReservationEventPublisher eventPublisher;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM reservation_items");
        jdbcTemplate.update("DELETE FROM reservations");
        jdbcTemplate.update("DELETE FROM inventory");
        Mockito.reset(eventPublisher);
    }

    @Test
    void expiresHeldReservationAndReleasesStock() {
        inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-2", 5, 0);

        CreateReservationRequest request = new CreateReservationRequest(
                "USER-1",
                "WH-1",
                List.of(
                        new ReservationItemRequest("ITEM-1", 4),
                        new ReservationItemRequest("ITEM-2", 2)
                )
        );
        ResponseEntity<ReservationResponse> reserveResp = restTemplate.postForEntity(
                "/reservations", request, ReservationResponse.class
        );
        assertThat(reserveResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ReservationResponse held = reserveResp.getBody();
        assertThat(held).isNotNull();
        assertThat(held.expiresAt()).isAfter(Instant.now());

        backdateExpiry(held.reservationId(), 60);

        int expiredCount = leaseExpiryWorker.releaseExpiredReservations();
        assertThat(expiredCount).isEqualTo(1);

        ResponseEntity<ReservationResponse> getResp = restTemplate.getForEntity(
                "/reservations/{id}", ReservationResponse.class, held.reservationId()
        );
        assertThat(getResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getResp.getBody()).isNotNull();
        assertThat(getResp.getBody().status()).isEqualTo(ReservationStatus.EXPIRED);

        InventoryRow item1 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
        assertThat(item1.availableQty()).isEqualTo(10);
        assertThat(item1.reservedQty()).isZero();

        InventoryRow item2 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-2").orElseThrow();
        assertThat(item2.availableQty()).isEqualTo(5);
        assertThat(item2.reservedQty()).isZero();

        ArgumentCaptor<ReservationEvent> eventCaptor = ArgumentCaptor.forClass(ReservationEvent.class);
        verify(eventPublisher, times(2)).publish(eventCaptor.capture());
        List<ReservationEvent> events = eventCaptor.getAllValues();
        assertThat(events.get(0).eventType()).isEqualTo(ReservationEventType.RESERVATION_CREATED);
        assertThat(events.get(1).eventType()).isEqualTo(ReservationEventType.RESERVATION_EXPIRED);

        ResponseEntity<String> lateConfirm = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, String.class, held.reservationId()
        );
        assertThat(lateConfirm.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void doesNotExpireActiveHeldOrConfirmedReservations() {
        inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-2", 10, 0);

        ReservationResponse activeHeld = restTemplate.postForEntity(
                "/reservations",
                new CreateReservationRequest("USER-1", "WH-1", List.of(new ReservationItemRequest("ITEM-1", 3))),
                ReservationResponse.class
        ).getBody();
        assertThat(activeHeld).isNotNull();

        ReservationResponse toConfirm = restTemplate.postForEntity(
                "/reservations",
                new CreateReservationRequest("USER-2", "WH-1", List.of(new ReservationItemRequest("ITEM-2", 4))),
                ReservationResponse.class
        ).getBody();
        assertThat(toConfirm).isNotNull();

        ResponseEntity<ReservationResponse> confirmResp = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, ReservationResponse.class, toConfirm.reservationId()
        );
        assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        backdateExpiry(toConfirm.reservationId(), 60);

        int expiredCount = leaseExpiryWorker.releaseExpiredReservations();
        assertThat(expiredCount).isZero();

        ReservationResponse stillHeld = restTemplate.getForEntity(
                "/reservations/{id}", ReservationResponse.class, activeHeld.reservationId()
        ).getBody();
        assertThat(stillHeld).isNotNull();
        assertThat(stillHeld.status()).isEqualTo(ReservationStatus.HELD);

        ReservationResponse stillConfirmed = restTemplate.getForEntity(
                "/reservations/{id}", ReservationResponse.class, toConfirm.reservationId()
        ).getBody();
        assertThat(stillConfirmed).isNotNull();
        assertThat(stillConfirmed.status()).isEqualTo(ReservationStatus.CONFIRMED);

        InventoryRow item1 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
        assertThat(item1.availableQty()).isEqualTo(7);
        assertThat(item1.reservedQty()).isEqualTo(3);

        InventoryRow item2 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-2").orElseThrow();
        assertThat(item2.availableQty()).isEqualTo(6);
        assertThat(item2.reservedQty()).isZero();
    }

    @Test
    void expiryIsIdempotentWhenCalledRepeatedly() {
        inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);

        ReservationResponse held = restTemplate.postForEntity(
                "/reservations",
                new CreateReservationRequest("USER-1", "WH-1", List.of(new ReservationItemRequest("ITEM-1", 4))),
                ReservationResponse.class
        ).getBody();
        assertThat(held).isNotNull();
        backdateExpiry(held.reservationId(), 60);

        boolean first = reservationService.expireReservation(held.reservationId());
        boolean second = reservationService.expireReservation(held.reservationId());

        assertThat(first).isTrue();
        assertThat(second).isFalse();

        InventoryRow item1 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
        assertThat(item1.availableQty()).isEqualTo(10);
        assertThat(item1.reservedQty()).isZero();

        ArgumentCaptor<ReservationEvent> eventCaptor = ArgumentCaptor.forClass(ReservationEvent.class);
        verify(eventPublisher, times(2)).publish(eventCaptor.capture());
        assertThat(eventCaptor.getAllValues().get(0).eventType()).isEqualTo(ReservationEventType.RESERVATION_CREATED);
        assertThat(eventCaptor.getAllValues().get(1).eventType()).isEqualTo(ReservationEventType.RESERVATION_EXPIRED);
    }

    @Test
    void concurrentConfirmAndExpiryRaceHasExactlyOneWinner() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 5; round++) {
                jdbcTemplate.update("DELETE FROM reservation_items");
                jdbcTemplate.update("DELETE FROM reservations");
                jdbcTemplate.update("DELETE FROM inventory");

                inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);

                ReservationResponse held = restTemplate.postForEntity(
                        "/reservations",
                        new CreateReservationRequest("USER-" + round, "WH-1", List.of(new ReservationItemRequest("ITEM-1", 3))),
                        ReservationResponse.class
                ).getBody();
                assertThat(held).isNotNull();
                backdateExpiry(held.reservationId(), 60);

                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch go = new CountDownLatch(1);

                Future<ResponseEntity<String>> confirmFuture = executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    return restTemplate.postForEntity(
                            "/reservations/{id}/confirm", null, String.class, held.reservationId()
                    );
                });

                Future<Boolean> expireFuture = executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    return reservationService.expireReservation(held.reservationId());
                });

                ready.await();
                go.countDown();

                ResponseEntity<String> confirmResp = confirmFuture.get();
                boolean expired = expireFuture.get();

                ReservationResponse finalState = restTemplate.getForEntity(
                        "/reservations/{id}", ReservationResponse.class, held.reservationId()
                ).getBody();
                assertThat(finalState).isNotNull();

                InventoryRow row = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
                assertThat(row.reservedQty()).isZero();

                if (confirmResp.getStatusCode() == HttpStatus.OK) {
                    assertThat(expired).isFalse();
                    assertThat(finalState.status()).isEqualTo(ReservationStatus.CONFIRMED);
                    assertThat(row.availableQty()).isEqualTo(7);
                } else {
                    assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(expired).isTrue();
                    assertThat(finalState.status()).isEqualTo(ReservationStatus.EXPIRED);
                    assertThat(row.availableQty()).isEqualTo(10);
                }
            }
        }
    }

    private void backdateExpiry(String reservationId, long secondsAgo) {
        jdbcTemplate.update(
                "UPDATE reservations SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(secondsAgo)),
                reservationId
        );
    }
}
