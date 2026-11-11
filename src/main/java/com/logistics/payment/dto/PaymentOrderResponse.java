package com.logistics.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentOrderResponse {
    private boolean success;
    private String orderId;
    private BigDecimal amount;
    private String currency;
    private String razorpayKeyId;
    private String status; // CREATED, FAILED, CACHED_IDEMPOTENT
    private String message;
    private String idempotencyKey;
}

