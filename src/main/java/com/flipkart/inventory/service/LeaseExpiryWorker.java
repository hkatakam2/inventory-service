package com.flipkart.inventory.service;

import com.flipkart.inventory.repository.ReservationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

@Component
public class LeaseExpiryWorker {

    private static final Logger log = LoggerFactory.getLogger(LeaseExpiryWorker.class);

    private final ReservationRepository reservationRepository;
    private final ReservationService reservationService;
    private final int batchSize;

    public LeaseExpiryWorker(ReservationRepository reservationRepository,
                             ReservationService reservationService,
                             @Value("${inventory.expiry.batch-size:100}") int batchSize) {
        this.reservationRepository = reservationRepository;
        this.reservationService = reservationService;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${inventory.expiry.fixed-delay-ms:30000}")
    public int releaseExpiredReservations() {
        List<String> expiredIds = reservationRepository.findExpiredHeldReservationIds(Instant.now(), batchSize);
        int expiredCount = 0;
        for (String reservationId : expiredIds) {
            try {
                if (reservationService.expireReservation(reservationId)) {
                    expiredCount++;
                }
            } catch (Exception ex) {
                log.error("Failed to expire reservation {}", reservationId, ex);
            }
        }
        return expiredCount;
    }
}
