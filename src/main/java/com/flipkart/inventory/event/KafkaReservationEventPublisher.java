package com.flipkart.inventory.event;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "inventory.kafka.enabled", havingValue = "true")
public class KafkaReservationEventPublisher implements ReservationEventPublisher {

    private final KafkaTemplate<Object, Object> kafkaTemplate;
    private final String topic;

    public KafkaReservationEventPublisher(
            KafkaTemplate<Object, Object> kafkaTemplate,
            @Value("${inventory.kafka.topic:inventory.reservation.events}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    @Override
    public void publish(ReservationEvent event) {
        kafkaTemplate.send(topic, event.reservationId(), event);
    }
}
