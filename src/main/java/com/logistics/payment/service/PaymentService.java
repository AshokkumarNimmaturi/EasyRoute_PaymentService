package com.logistics.payment.service;

import com.logistics.payment.dto.PaymentOrderRequest;
import com.logistics.payment.dto.PaymentOrderResponse;
import com.logistics.payment.dto.PaymentVerifyRequest;
import com.logistics.payment.dto.PaymentVerifyResponse;
import com.logistics.payment.entity.PaymentTransaction;
import com.logistics.payment.repository.PaymentTransactionRepository;
import com.razorpay.Order;
import com.razorpay.RazorpayClient;
import com.razorpay.Utils;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    @Value("${razorpay.key.id:rzp_test_placeholder}")
    private String razorpayKeyId;

    @Value("${razorpay.key.secret:dummy_secret}")
    private String razorpayKeySecret;

    @Autowired
    private PaymentTransactionRepository transactionRepository;

    @Transactional
    public PaymentOrderResponse createOrder(PaymentOrderRequest request) {
        log.info("[PAYMENT-SERVICE] Processing createOrder for shipmentId: {}, amount: {}, key: {}",
                request.getShipmentId(), request.getAmount(), request.getIdempotencyKey());

        // 1. Database-backed Idempotency Check
        if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank()) {
            Optional<PaymentTransaction> existing = transactionRepository.findByIdempotencyKey(request.getIdempotencyKey());
            if (existing.isPresent()) {
                PaymentTransaction tx = existing.get();
                log.warn("[IDEMPOTENCY] Detected duplicate request with key: {}. Returning DB-cached order response.",
                        request.getIdempotencyKey());
                return PaymentOrderResponse.builder()
                        .success(true)
                        .orderId(tx.getOrderId())
                        .amount(tx.getAmount())
                        .currency(tx.getCurrency())
                        .razorpayKeyId(razorpayKeyId)
                        .status("CACHED_IDEMPOTENT")
                        .message("Returned cached response for duplicate idempotency key: " + request.getIdempotencyKey())
                        .idempotencyKey(request.getIdempotencyKey())
                        .build();
            }
        }

        String orderId;
        boolean isMock = razorpayKeyId.contains("placeholder") || razorpayKeySecret.contains("dummy");

        if (isMock) {
            orderId = "order_mock_" + System.currentTimeMillis();
            log.info("[MOCK RAZORPAY] Generated mock order ID: {}", orderId);
        } else {
            try {
                RazorpayClient razorpay = new RazorpayClient(razorpayKeyId, razorpayKeySecret);
                JSONObject orderRequest = new JSONObject();
                int amountInPaise = request.getAmount().multiply(BigDecimal.valueOf(100)).intValue();
                orderRequest.put("amount", amountInPaise);
                orderRequest.put("currency", request.getCurrency() != null ? request.getCurrency() : "INR");
                orderRequest.put("receipt", "rcpt_" + (request.getShipmentId() != null ? request.getShipmentId() : System.currentTimeMillis()));

                Order order = razorpay.orders.create(orderRequest);
                orderId = order.get("id");
                log.info("[RAZORPAY API] Successfully generated live order ID: {}", orderId);
            } catch (Exception e) {
                log.error("[RAZORPAY ERROR] Failed to connect to Razorpay: {}", e.getMessage());
                throw new RuntimeException("Payment Gateway Error: " + e.getMessage(), e);
            }
        }

        // Persist transaction to PostgreSQL
        PaymentTransaction transaction = PaymentTransaction.builder()
                .shipmentId(request.getShipmentId())
                .orderId(orderId)
                .amount(request.getAmount())
                .currency(request.getCurrency() != null ? request.getCurrency() : "INR")
                .status("CREATED")
                .customerEmail(request.getCustomerEmail())
                .idempotencyKey(request.getIdempotencyKey())
                .build();
        transactionRepository.save(transaction);

        return PaymentOrderResponse.builder()
                .success(true)
                .orderId(orderId)
                .amount(request.getAmount())
                .currency(request.getCurrency() != null ? request.getCurrency() : "INR")
                .razorpayKeyId(razorpayKeyId)
                .status("CREATED")
                .message("Payment order created successfully")
                .idempotencyKey(request.getIdempotencyKey())
                .build();
    }

    @Transactional
    public PaymentVerifyResponse verifyPayment(PaymentVerifyRequest request) {
        log.info("[PAYMENT-SERVICE] Verifying payment for orderId: {}, paymentId: {}",
                request.getRazorpayOrderId(), request.getRazorpayPaymentId());

        boolean isMock = "mock_signature".equals(request.getRazorpaySignature())
                || razorpayKeySecret.contains("dummy")
                || (request.getRazorpaySignature() != null && request.getRazorpaySignature().startsWith("mock_"));

        boolean isValid = false;
        if (isMock) {
            log.info("[MOCK VERIFICATION] Auto-approving signature for mock environment");
            isValid = true;
        } else {
            try {
                JSONObject options = new JSONObject();
                options.put("razorpay_order_id", request.getRazorpayOrderId());
                options.put("razorpay_payment_id", request.getRazorpayPaymentId());
                options.put("razorpay_signature", request.getRazorpaySignature());

                isValid = Utils.verifyPaymentSignature(options, razorpayKeySecret);
            } catch (Exception e) {
                log.error("[VERIFY ERROR] Exception while verifying signature: {}", e.getMessage());
                isValid = false;
            }
        }

        // Update transaction in PostgreSQL
        Optional<PaymentTransaction> optTx = transactionRepository.findByOrderId(request.getRazorpayOrderId());
        if (optTx.isPresent()) {
            PaymentTransaction tx = optTx.get();
            tx.setStatus(isValid ? "SUCCESS" : "FAILED");
            tx.setPaymentId(request.getRazorpayPaymentId());
            transactionRepository.save(tx);
        }

        return PaymentVerifyResponse.builder()
                .verified(isValid)
                .paymentId(request.getRazorpayPaymentId())
                .orderId(request.getRazorpayOrderId())
                .status(isValid ? "SUCCESS" : "FAILED")
                .message(isValid ? "Signature verified successfully" : "Invalid payment signature")
                .build();
    }
}
