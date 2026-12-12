package com.flipkart.inventory;

import com.flipkart.inventory.dto.CreateReservationRequest;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.dto.ReservationResponse;
import java.util.List;
import com.flipkart.inventory.model.InventoryRow;
import com.flipkart.inventory.model.ReservationStatus;
import com.flipkart.inventory.repository.InventoryRepository;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ReservationSlice1IntegrationTest {

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM reservation_items");
        jdbcTemplate.update("DELETE FROM reservations");
        jdbcTemplate.update("DELETE FROM inventory");
    }

    @Test
    void reserveAndConfirmSingleItem() {
        inventoryRepository.insertStock("WH-1", "ITEM-1", 10, 0);

        CreateReservationRequest request = new CreateReservationRequest(
                "USER-1", "WH-1", List.of(new ReservationItemRequest("ITEM-1", 3))
        );
        ResponseEntity<ReservationResponse> reserveResp = restTemplate.postForEntity(
                "/reservations", request, ReservationResponse.class
        );

        assertThat(reserveResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ReservationResponse held = reserveResp.getBody();
        assertThat(held).isNotNull();
        assertThat(held.status()).isEqualTo(ReservationStatus.HELD);
        assertThat(held.items()).hasSize(1);
        assertThat(held.items().getFirst().itemId()).isEqualTo("ITEM-1");
        assertThat(held.items().getFirst().quantity()).isEqualTo(3);

        InventoryRow afterReserve = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
        assertThat(afterReserve.availableQty()).isEqualTo(7);
        assertThat(afterReserve.reservedQty()).isEqualTo(3);

        ResponseEntity<ReservationResponse> confirmResp = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, ReservationResponse.class, held.reservationId()
        );

        assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        ReservationResponse confirmed = confirmResp.getBody();
        assertThat(confirmed).isNotNull();
        assertThat(confirmed.status()).isEqualTo(ReservationStatus.CONFIRMED);

        InventoryRow afterConfirm = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-1").orElseThrow();
        assertThat(afterConfirm.availableQty()).isEqualTo(7);
        assertThat(afterConfirm.reservedQty()).isEqualTo(0);
    }

    @Test
    void reserveFailsWhenInsufficientStock() {
        inventoryRepository.insertStock("WH-1", "ITEM-2", 2, 0);

        CreateReservationRequest request = new CreateReservationRequest(
                "USER-1", "WH-1", List.of(new ReservationItemRequest("ITEM-2", 5))
        );
        ResponseEntity<String> reserveResp = restTemplate.postForEntity(
                "/reservations", request, String.class
        );

        assertThat(reserveResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        InventoryRow afterFailedReserve = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-2").orElseThrow();
        assertThat(afterFailedReserve.availableQty()).isEqualTo(2);
        assertThat(afterFailedReserve.reservedQty()).isEqualTo(0);

        Integer reservationCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class);
        assertThat(reservationCount).isZero();
    }

    @Test
    void confirmFailsWhenAlreadyConfirmed() {
        inventoryRepository.insertStock("WH-1", "ITEM-3", 5, 0);

        CreateReservationRequest request = new CreateReservationRequest(
                "USER-1", "WH-1", List.of(new ReservationItemRequest("ITEM-3", 1))
        );
        ReservationResponse held = restTemplate.postForEntity(
                "/reservations", request, ReservationResponse.class
        ).getBody();
        assertThat(held).isNotNull();

        ResponseEntity<ReservationResponse> firstConfirm = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, ReservationResponse.class, held.reservationId()
        );
        assertThat(firstConfirm.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> secondConfirm = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, String.class, held.reservationId()
        );
        assertThat(secondConfirm.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        InventoryRow inventory = inventoryRepository.findByWarehouseAndItem("WH-1", "ITEM-3").orElseThrow();
        assertThat(inventory.availableQty()).isEqualTo(4);
        assertThat(inventory.reservedQty()).isEqualTo(0);
    }

    @Test
    void confirmFailsWhenReservationNotFound() {
        ResponseEntity<String> resp = restTemplate.postForEntity(
                "/reservations/{id}/confirm", null, String.class, "does-not-exist"
        );
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
