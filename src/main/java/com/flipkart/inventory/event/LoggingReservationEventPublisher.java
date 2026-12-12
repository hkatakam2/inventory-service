package com.flipkart.inventory.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "inventory.kafka.enabled", havingValue = "false", matchIfMissing = true)
public class LoggingReservationEventPublisher implements ReservationEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(LoggingReservationEventPublisher.class);

    @Override
    public void publish(ReservationEvent event) {
        log.info("Published {} for reservation={} warehouse={} status={} items={}",
                event.eventType(), event.reservationId(), event.warehouseId(), event.status(), event.items());
    }
}
