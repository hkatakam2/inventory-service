package com.flipkart.inventory;

import com.flipkart.inventory.dto.CreateReservationRequest;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.dto.ReservationResponse;
import com.flipkart.inventory.event.ReservationEvent;
import com.flipkart.inventory.event.ReservationEventPublisher;
import com.flipkart.inventory.event.ReservationEventType;
import com.flipkart.inventory.model.InventoryRow;
import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;
import com.flipkart.inventory.repository.InventoryRepository;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ReservationSlice2IntegrationTest {

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private InventoryRepository inventoryRepository;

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
    void reserveAndConfirmMultiItemCart() {
        inventoryRepository.insertStock("WH-1", "ITEM-A", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-B", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-C", 10, 0);

        CreateReservationRequest request = new CreateReservationRequest(
                "USER-1",
                "WH-1",
                List.of(
                        new ReservationItemRequest("ITEM-C", 2),
                        new ReservationItemRequest("ITEM-A", 1),
                        new ReservationItemRequest("ITEM-B", 3)
                )
        );

        ResponseEntity<ReservationResponse> reserveResp = restTemplate.postForEntity(
                "/reservations", request, ReservationResponse.class
        );

        assertThat(reserveResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ReservationResponse held = reserveResp.getBody();
        assertThat(held).isNotNull();
        assertThat(held.status()).isEqualTo(ReservationStatus.HELD);
        assertThat(held.items()).containsExactly(
                new ReservationItem("ITEM-A", 1),
                new ReservationItem("ITEM-B", 3),
                new ReservationItem("ITEM-C", 2)
        );

        assertThat(inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-A").orElseThrow().availableQty()).isEqualTo(9);
        assertThat(inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-B").orElseThrow().availableQty()).isEqualTo(7);
        assertThat(inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-C").orElseThrow().availableQty()).isEqualTo(8);

        ResponseEntity<ReservationResponse> confirmResp = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, ReservationResponse.class, held.reservationId()
        );
        assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(confirmResp.getBody()).isNotNull();
        assertThat(confirmResp.getBody().status()).isEqualTo(ReservationStatus.CONFIRMED);

        assertThat(inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-A").orElseThrow().reservedQty()).isZero();
        assertThat(inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-B").orElseThrow().reservedQty()).isZero();
        assertThat(inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-C").orElseThrow().reservedQty()).isZero();

        ArgumentCaptor<ReservationEvent> eventCaptor = ArgumentCaptor.forClass(ReservationEvent.class);
        verify(eventPublisher, times(2)).publish(eventCaptor.capture());
        List<ReservationEvent> events = eventCaptor.getAllValues();
        assertThat(events.get(0).eventType()).isEqualTo(ReservationEventType.RESERVATION_CREATED);
        assertThat(events.get(1).eventType()).isEqualTo(ReservationEventType.RESERVATION_CONFIRMED);
    }

    @Test
    void rollbackAllItemsWhenAnyItemHasInsufficientStock() {
        List<ReservationItemRequest> cart = new ArrayList<>();
        for (int i = 1; i <= 19; i++) {
            String itemId = String.format("ITEM-%02d", i);
            inventoryRepository.insertStock("WH-1", itemId, 10, 0);
            cart.add(new ReservationItemRequest(itemId, 2));
        }
        inventoryRepository.insertStock("WH-1", "ITEM-20", 1, 0);
        cart.add(new ReservationItemRequest("ITEM-20", 2));

        CreateReservationRequest request = new CreateReservationRequest("USER-1", "WH-1", cart);
        ResponseEntity<String> resp = restTemplate.postForEntity("/reservations", request, String.class);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        for (int i = 1; i <= 19; i++) {
            String itemId = String.format("ITEM-%02d", i);
            InventoryRow row = inventoryRepository.findByWarehouseAndItem("WH-1", itemId).orElseThrow();
            assertThat(row.availableQty()).isEqualTo(10);
            assertThat(row.reservedQty()).isZero();
        }
        InventoryRow item20 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-20").orElseThrow();
        assertThat(item20.availableQty()).isEqualTo(1);
        assertThat(item20.reservedQty()).isZero();

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservation_items", Integer.class)).isZero();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void mergesDuplicateItemsInCart() {
        inventoryRepository.insertStock("WH-1", "ITEM-A", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-B", 10, 0);

        CreateReservationRequest request = new CreateReservationRequest(
                "USER-1",
                "WH-1",
                List.of(
                        new ReservationItemRequest("ITEM-A", 2),
                        new ReservationItemRequest("ITEM-B", 1),
                        new ReservationItemRequest("ITEM-A", 3)
                )
        );

        ResponseEntity<ReservationResponse> resp = restTemplate.postForEntity(
                "/reservations", request, ReservationResponse.class
        );

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().items()).containsExactly(
                new ReservationItem("ITEM-A", 5),
                new ReservationItem("ITEM-B", 1)
        );

        InventoryRow itemA = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-A").orElseThrow();
        assertThat(itemA.availableQty()).isEqualTo(5);
        assertThat(itemA.reservedQty()).isEqualTo(5);

        InventoryRow itemB = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-B").orElseThrow();
        assertThat(itemB.availableQty()).isEqualTo(9);
        assertThat(itemB.reservedQty()).isEqualTo(1);
    }

    @Test
    void rejectsEmptyOrOversizedCart() {
        CreateReservationRequest emptyRequest = new CreateReservationRequest("USER-1", "WH-1", List.of());
        ResponseEntity<String> emptyResp = restTemplate.postForEntity("/reservations", emptyRequest, String.class);
        assertThat(emptyResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        List<ReservationItemRequest> oversized = new ArrayList<>();
        for (int i = 1; i <= 26; i++) {
            oversized.add(new ReservationItemRequest("ITEM-" + i, 1));
        }
        CreateReservationRequest oversizedRequest = new CreateReservationRequest("USER-1", "WH-1", oversized);
        ResponseEntity<String> oversizedResp = restTemplate.postForEntity("/reservations", oversizedRequest, String.class);
        assertThat(oversizedResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void concurrentOppositeOrderCartsDoNotDeadlock() throws Exception {
        inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);
        inventoryRepository.insertStock("WH-1", "ITEM-2", 10, 0);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 5; round++) {
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch go = new CountDownLatch(1);

                CreateReservationRequest cartA = new CreateReservationRequest(
                        "USER-A-" + round,
                        "WH-1",
                        List.of(new ReservationItemRequest("ITEM-1", 1), new ReservationItemRequest("ITEM-2", 1))
                );
                CreateReservationRequest cartB = new CreateReservationRequest(
                        "USER-B-" + round,
                        "WH-1",
                        List.of(new ReservationItemRequest("ITEM-2", 1), new ReservationItemRequest("ITEM-1", 1))
                );

                Future<ResponseEntity<ReservationResponse>> futureA = executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    return restTemplate.postForEntity("/reservations", cartA, ReservationResponse.class);
                });
                Future<ResponseEntity<ReservationResponse>> futureB = executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    return restTemplate.postForEntity("/reservations", cartB, ReservationResponse.class);
                });

                ready.await();
                go.countDown();

                assertThat(futureA.get().getStatusCode()).isEqualTo(HttpStatus.CREATED);
                assertThat(futureB.get().getStatusCode()).isEqualTo(HttpStatus.CREATED);
            }
        }

        InventoryRow item1 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
        assertThat(item1.availableQty()).isZero();
        assertThat(item1.reservedQty()).isEqualTo(10);

        InventoryRow item2 = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-2").orElseThrow();
        assertThat(item2.availableQty()).isZero();
        assertThat(item2.reservedQty()).isEqualTo(10);
    }
}
