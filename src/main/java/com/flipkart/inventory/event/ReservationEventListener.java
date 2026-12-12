package com.flipkart.inventory.event;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ReservationEventListener {

    private final ReservationEventPublisher reservationEventPublisher;

    public ReservationEventListener(ReservationEventPublisher reservationEventPublisher) {
        this.reservationEventPublisher = reservationEventPublisher;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handle(ReservationEvent event) {
        reservationEventPublisher.publish(event);
    }
}
