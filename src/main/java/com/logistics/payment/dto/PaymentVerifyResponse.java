package com.logistics.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentVerifyResponse {
    private boolean verified;
    private String paymentId;
    private String orderId;
    private String status; // SUCCESS, FAILED
    private String message;
}

