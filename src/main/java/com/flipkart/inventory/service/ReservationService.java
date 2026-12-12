package com.flipkart.inventory.service;

import com.flipkart.inventory.dto.CreateReservationRequest;
import com.flipkart.inventory.dto.ReservationItemRequest;
import com.flipkart.inventory.dto.ReservationResponse;
import com.flipkart.inventory.event.ReservationEvent;
import com.flipkart.inventory.event.ReservationEventType;
import com.flipkart.inventory.exception.InsufficientStockException;
import com.flipkart.inventory.exception.InvalidReservationStateException;
import com.flipkart.inventory.exception.ReservationNotFoundException;
import com.flipkart.inventory.model.InventoryRow;
import com.flipkart.inventory.model.Reservation;
import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;
import com.flipkart.inventory.repository.InventoryRepository;
import com.flipkart.inventory.repository.ReservationRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

@Service
public class ReservationService {

    private final InventoryRepository inventoryRepository;
    private final ReservationRepository reservationRepository;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final Duration leaseDuration;

    public ReservationService(InventoryRepository inventoryRepository,
                              ReservationRepository reservationRepository,
                              ApplicationEventPublisher applicationEventPublisher,
                              @Value("${inventory.reservation.lease-duration:10m}") Duration leaseDuration) {
        this.inventoryRepository = inventoryRepository;
        this.reservationRepository = reservationRepository;
        this.applicationEventPublisher = applicationEventPublisher;
        this.leaseDuration = leaseDuration;
    }

    @Transactional
    public ReservationResponse createReservation(CreateReservationRequest request) {
        // Canonicalize and sort by itemId within the warehouse to prevent circular deadlocks.
        Map<String, Integer> sortedItems = new TreeMap<>();
        for (ReservationItemRequest item : request.items()) {
            sortedItems.merge(item.itemId(), item.quantity(), Integer::sum);
        }

        for (Map.Entry<String, Integer> entry : sortedItems.entrySet()) {
            String itemId = entry.getKey();
            int qty = entry.getValue();

            InventoryRow row = inventoryRepository.findByWarehouseAndItemForUpdate(request.warehouseId(), itemId)
                    .orElseThrow(() -> new InsufficientStockException(
                            "Insufficient stock for item " + itemId + " in warehouse " + request.warehouseId()
                    ));
            if (row.availableQty() < qty) {
                throw new InsufficientStockException(
                        "Insufficient stock for item " + itemId + " in warehouse " + request.warehouseId()
                );
            }

            int updated = inventoryRepository.reserveStock(request.warehouseId(), itemId, qty);
            if (updated == 0) {
                throw new InsufficientStockException(
                        "Insufficient stock for item " + itemId + " in warehouse " + request.warehouseId()
                );
            }
        }

        String reservationId = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plus(leaseDuration);
        reservationRepository.insertReservation(
                reservationId,
                request.userId(),
                request.warehouseId(),
                ReservationStatus.HELD,
                expiresAt
        );

        List<ReservationItem> reservedItems = new ArrayList<>(sortedItems.size());
        for (Map.Entry<String, Integer> entry : sortedItems.entrySet()) {
            reservationRepository.insertReservationItem(reservationId, entry.getKey(), entry.getValue());
            reservedItems.add(new ReservationItem(entry.getKey(), entry.getValue()));
        }

        applicationEventPublisher.publishEvent(new ReservationEvent(
                ReservationEventType.RESERVATION_CREATED,
                reservationId,
                request.userId(),
                request.warehouseId(),
                ReservationStatus.HELD,
                reservedItems,
                Instant.now()
        ));

        return new ReservationResponse(
                reservationId,
                request.userId(),
                request.warehouseId(),
                ReservationStatus.HELD,
                expiresAt,
                reservedItems
        );
    }

    @Transactional
    public ReservationResponse confirmReservation(String reservationId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new ReservationNotFoundException("Reservation not found: " + reservationId));

        if (reservation.status() != ReservationStatus.HELD) {
            throw new InvalidReservationStateException(
                    "Reservation " + reservationId + " cannot be confirmed from state " + reservation.status()
            );
        }

        int statusUpdated = reservationRepository.updateStatus(
                reservationId,
                ReservationStatus.HELD,
                ReservationStatus.CONFIRMED
        );
        if (statusUpdated == 0) {
            throw new InvalidReservationStateException(
                    "Reservation " + reservationId + " state changed concurrently"
            );
        }

        for (ReservationItem item : reservation.items()) {
            int stockUpdated = inventoryRepository.confirmReservedStock(
                    reservation.warehouseId(),
                    item.itemId(),
                    item.quantity()
            );
            if (stockUpdated == 0) {
                throw new IllegalStateException(
                        "Reserved stock missing for item " + item.itemId() + " in warehouse " + reservation.warehouseId()
                );
            }
        }

        applicationEventPublisher.publishEvent(new ReservationEvent(
                ReservationEventType.RESERVATION_CONFIRMED,
                reservation.id(),
                reservation.userId(),
                reservation.warehouseId(),
                ReservationStatus.CONFIRMED,
                reservation.items(),
                Instant.now()
        ));

        return new ReservationResponse(
                reservation.id(),
                reservation.userId(),
                reservation.warehouseId(),
                ReservationStatus.CONFIRMED,
                reservation.expiresAt(),
                reservation.items()
        );
    }

    @Transactional
    public boolean expireReservation(String reservationId) {
        // Idempotent state guard: only one concurrent caller can win HELD -> EXPIRED.
        int updated = reservationRepository.updateStatus(
                reservationId,
                ReservationStatus.HELD,
                ReservationStatus.EXPIRED
        );
        if (updated == 0) {
            return false;
        }

        Reservation reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new ReservationNotFoundException("Reservation not found: " + reservationId));

        for (ReservationItem item : reservation.items()) {
            int released = inventoryRepository.releaseReservedStock(
                    reservation.warehouseId(),
                    item.itemId(),
                    item.quantity()
            );
            if (released == 0) {
                throw new IllegalStateException(
                        "Reserved stock missing for item " + item.itemId() + " in warehouse " + reservation.warehouseId()
                );
            }
        }

        applicationEventPublisher.publishEvent(new ReservationEvent(
                ReservationEventType.RESERVATION_EXPIRED,
                reservation.id(),
                reservation.userId(),
                reservation.warehouseId(),
                ReservationStatus.EXPIRED,
                reservation.items(),
                Instant.now()
        ));

        return true;
    }

    @Transactional(readOnly = true)
    public ReservationResponse getReservation(String reservationId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new ReservationNotFoundException("Reservation not found: " + reservationId));

        return new ReservationResponse(
                reservation.id(),
                reservation.userId(),
                reservation.warehouseId(),
                reservation.status(),
                reservation.expiresAt(),
                reservation.items()
        );
    }
}
