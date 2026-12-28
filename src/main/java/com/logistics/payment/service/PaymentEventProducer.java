package com.logistics.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.logistics.payment.dto.PaymentEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentEventProducer {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Value("${app.kafka.topics.payment-events:payment-events}")
    private String paymentEventsTopic;

    public void publish(PaymentEvent event) {
        final String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            log.error("[KAFKA] Failed to serialize PaymentEvent for orderId={}: {}", event.getOrderId(), e.getMessage());
            return;
        }

        String partitionKey = event.getShipmentId() != null && !event.getShipmentId().isBlank()
                ? event.getShipmentId()
                : event.getOrderId();

        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sendToKafka(partitionKey, payload, event);
                }
            });
        } else {
            sendToKafka(partitionKey, payload, event);
        }
    }

    private void sendToKafka(String key, String payload, PaymentEvent event) {
        kafkaTemplate.send(paymentEventsTopic, key, payload)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("[KAFKA] Failed to publish {} for orderId={}: {}",
                                event.getEventType(), event.getOrderId(), ex.getMessage());
                    } else {
                        log.info("[KAFKA] Published {} to topic={} partition={} offset={} key={}",
                                event.getEventType(),
                                paymentEventsTopic,
                                result.getRecordMetadata().partition(),
                                result.getRecordMetadata().offset(),
                                key);
                    }
                });
    }
}
