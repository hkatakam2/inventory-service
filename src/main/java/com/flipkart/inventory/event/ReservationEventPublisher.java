package com.flipkart.inventory.event;

public interface ReservationEventPublisher {

    void publish(ReservationEvent event);
}
