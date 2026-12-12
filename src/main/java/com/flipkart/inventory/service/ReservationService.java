package com.flipkart.inventory.service;

import com.flipkart.inventory.dto.CreateReservationRequest;
import com.flipkart.inventory.dto.ReservationResponse;
import com.flipkart.inventory.exception.InsufficientStockException;
import com.flipkart.inventory.exception.InvalidReservationStateException;
import com.flipkart.inventory.exception.ReservationNotFoundException;
import com.flipkart.inventory.model.Reservation;
import com.flipkart.inventory.model.ReservationItem;
import com.flipkart.inventory.model.ReservationStatus;
import com.flipkart.inventory.repository.InventoryRepository;
import com.flipkart.inventory.repository.ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class ReservationService {

    private final InventoryRepository inventoryRepository;
    private final ReservationRepository reservationRepository;

    public ReservationService(InventoryRepository inventoryRepository,
                              ReservationRepository reservationRepository) {
        this.inventoryRepository = inventoryRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public ReservationResponse createReservation(CreateReservationRequest request) {
        int updated = inventoryRepository.reserveStock(
                request.warehouseId(),
                request.itemId(),
                request.quantity()
        );
        if (updated == 0) {
            throw new InsufficientStockException(
                    "Insufficient stock for item " + request.itemId() + " in warehouse " + request.warehouseId()
            );
        }

        String reservationId = UUID.randomUUID().toString();
        reservationRepository.insertReservation(
                reservationId,
                request.userId(),
                request.warehouseId(),
                ReservationStatus.HELD
        );
        reservationRepository.insertReservationItem(reservationId, request.itemId(), request.quantity());

        return new ReservationResponse(
                reservationId,
                request.userId(),
                request.warehouseId(),
                ReservationStatus.HELD,
                List.of(new ReservationItem(request.itemId(), request.quantity()))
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

        return new ReservationResponse(
                reservation.id(),
                reservation.userId(),
                reservation.warehouseId(),
                ReservationStatus.CONFIRMED,
                reservation.items()
        );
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
                reservation.items()
        );
    }
}
