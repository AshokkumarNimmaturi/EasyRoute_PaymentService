package com.logistics.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentEvent {
    private String eventId;
    private String eventType; // PAYMENT_SUCCEEDED, PAYMENT_FAILED
    private String shipmentId;
    private String orderId;
    private String paymentId;
    private BigDecimal amount;
    private String currency;
    private String customerEmail;
    private String status; // SUCCESS, FAILED
    private String message;
    private Instant occurredAt;
}
