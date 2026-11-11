package com.logistics.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentVerifyRequest {
    private String shipmentId;
    private String razorpayOrderId;
    private String razorpayPaymentId;
    private String razorpaySignature;
}

