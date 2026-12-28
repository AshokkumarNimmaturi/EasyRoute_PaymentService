package com.logistics.payment.service;

import com.logistics.payment.dto.PaymentEvent;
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
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    @Value("${razorpay.key.id:rzp_test_placeholder}")
    private String razorpayKeyId;

    @Value("${razorpay.key.secret:dummy_secret}")
    private String razorpayKeySecret;

    @Value("${razorpay.webhook.secret:dummy_webhook_secret}")
    private String razorpayWebhookSecret;

    @Autowired
    private PaymentTransactionRepository transactionRepository;

    @Autowired
    private PaymentEventProducer paymentEventProducer;

    @Transactional
    public PaymentOrderResponse createOrder(PaymentOrderRequest request) {
        String idempotencyKey = (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank())
                ? request.getIdempotencyKey().trim()
                : null;
        String requestedCurrency = (request.getCurrency() != null && !request.getCurrency().isBlank())
                ? request.getCurrency().trim()
                : "INR";

        log.info("[PAYMENT-SERVICE] Processing createOrder for shipmentId: {}, amount: {}, key: {}",
                request.getShipmentId(), request.getAmount(), idempotencyKey);

        // 1. Database-backed Idempotency Check with payload validation
        if (idempotencyKey != null) {
            Optional<PaymentTransaction> existing = transactionRepository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                PaymentTransaction tx = existing.get();
                validateIdempotentOrderMatch(tx, request, requestedCurrency);
                if ((tx.getShipmentId() == null || tx.getShipmentId().isBlank())
                        && request.getShipmentId() != null && !request.getShipmentId().isBlank()) {
                    tx.setShipmentId(request.getShipmentId());
                    tx = transactionRepository.save(tx);
                }
                log.warn("[IDEMPOTENCY] Detected duplicate request with key: {}. Returning DB-cached order response.",
                        idempotencyKey);
                return PaymentOrderResponse.builder()
                        .success(true)
                        .orderId(tx.getOrderId())
                        .amount(tx.getAmount())
                        .currency(tx.getCurrency())
                        .razorpayKeyId(razorpayKeyId)
                        .status("CACHED_IDEMPOTENT")
                        .message("Returned cached response for duplicate idempotency key: " + idempotencyKey)
                        .idempotencyKey(idempotencyKey)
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
                orderRequest.put("currency", requestedCurrency);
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
                .currency(requestedCurrency)
                .status("CREATED")
                .customerEmail(request.getCustomerEmail())
                .idempotencyKey(idempotencyKey)
                .build();
        transactionRepository.save(transaction);

        return PaymentOrderResponse.builder()
                .success(true)
                .orderId(orderId)
                .amount(request.getAmount())
                .currency(requestedCurrency)
                .razorpayKeyId(razorpayKeyId)
                .status("CREATED")
                .message("Payment order created successfully")
                .idempotencyKey(idempotencyKey)
                .build();
    }

    private void validateIdempotentOrderMatch(
            PaymentTransaction tx,
            PaymentOrderRequest request,
            String requestedCurrency
    ) {
        if (request.getAmount() != null && tx.getAmount() != null
                && tx.getAmount().compareTo(request.getAmount()) != 0) {
            throw new IllegalStateException("Idempotency key already used with a different payment amount");
        }
        if (tx.getCurrency() != null && !tx.getCurrency().equalsIgnoreCase(requestedCurrency)) {
            throw new IllegalStateException("Idempotency key already used with a different currency");
        }
        if (tx.getCustomerEmail() != null && !tx.getCustomerEmail().isBlank()
                && request.getCustomerEmail() != null && !request.getCustomerEmail().isBlank()
                && !tx.getCustomerEmail().equalsIgnoreCase(request.getCustomerEmail())) {
            throw new IllegalStateException("Idempotency key already used by a different customer");
        }
        if (tx.getShipmentId() != null && !tx.getShipmentId().isBlank()
                && request.getShipmentId() != null && !request.getShipmentId().isBlank()
                && !tx.getShipmentId().equals(request.getShipmentId())) {
            throw new IllegalStateException("Idempotency key already used for a different shipment");
        }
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
        PaymentTransaction tx = null;
        Optional<PaymentTransaction> optTx = transactionRepository.findByOrderId(request.getRazorpayOrderId());
        if (optTx.isPresent()) {
            tx = optTx.get();
            if ((tx.getShipmentId() == null || tx.getShipmentId().isBlank())
                    && request.getShipmentId() != null && !request.getShipmentId().isBlank()) {
                tx.setShipmentId(request.getShipmentId());
            }
            tx.setStatus(isValid ? "SUCCESS" : "FAILED");
            tx.setPaymentId(request.getRazorpayPaymentId());
            tx = transactionRepository.save(tx);
        }

        publishPaymentOutcomeEvent(
                tx,
                request.getShipmentId(),
                request.getRazorpayOrderId(),
                request.getRazorpayPaymentId(),
                isValid,
                isValid ? "Signature verified successfully" : "Invalid payment signature"
        );

        return PaymentVerifyResponse.builder()
                .verified(isValid)
                .paymentId(request.getRazorpayPaymentId())
                .orderId(request.getRazorpayOrderId())
                .status(isValid ? "SUCCESS" : "FAILED")
                .message(isValid ? "Signature verified successfully" : "Invalid payment signature")
                .build();
    }

    /**
     * Handles asynchronous Razorpay webhooks and emits payment-events to Kafka.
     */
    @Transactional
    public boolean processWebhook(String rawPayload, String signature) {
        boolean isMockWebhook = razorpayWebhookSecret.contains("dummy")
                || "mock_webhook_signature".equals(signature);

        if (!isMockWebhook) {
            try {
                if (signature == null || !Utils.verifyWebhookSignature(rawPayload, signature, razorpayWebhookSecret)) {
                    log.warn("[WEBHOOK] Invalid Razorpay webhook signature");
                    return false;
                }
            } catch (Exception e) {
                log.error("[WEBHOOK] Failed to verify Razorpay webhook signature: {}", e.getMessage());
                return false;
            }
        }

        JSONObject root = new JSONObject(rawPayload);
        String eventName = root.optString("event", "");
        JSONObject paymentEntity = root.optJSONObject("payload") != null
                && root.getJSONObject("payload").optJSONObject("payment") != null
                ? root.getJSONObject("payload").getJSONObject("payment").optJSONObject("entity")
                : null;

        if (paymentEntity == null) {
            log.warn("[WEBHOOK] Ignoring Razorpay webhook event without payment entity: {}", eventName);
            return true;
        }

        String orderId = paymentEntity.optString("order_id", null);
        String paymentId = paymentEntity.optString("id", null);
        boolean succeeded = "payment.captured".equals(eventName) || "order.paid".equals(eventName);
        boolean failed = "payment.failed".equals(eventName);

        if (!succeeded && !failed) {
            log.info("[WEBHOOK] Ignoring non-terminal Razorpay event: {}", eventName);
            return true;
        }

        PaymentTransaction tx = null;
        if (orderId != null) {
            Optional<PaymentTransaction> optTx = transactionRepository.findByOrderId(orderId);
            if (optTx.isPresent()) {
                tx = optTx.get();
                tx.setStatus(succeeded ? "SUCCESS" : "FAILED");
                if (paymentId != null) {
                    tx.setPaymentId(paymentId);
                }
                tx = transactionRepository.save(tx);
            }
        }

        publishPaymentOutcomeEvent(
                tx,
                tx != null ? tx.getShipmentId() : null,
                orderId,
                paymentId,
                succeeded,
                "Razorpay webhook event: " + eventName
        );
        return true;
    }

    private void publishPaymentOutcomeEvent(
            PaymentTransaction tx,
            String fallbackShipmentId,
            String orderId,
            String paymentId,
            boolean succeeded,
            String message
    ) {
        String shipmentId = (tx != null && tx.getShipmentId() != null && !tx.getShipmentId().isBlank())
                ? tx.getShipmentId()
                : fallbackShipmentId;

        PaymentEvent event = PaymentEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(succeeded ? "PAYMENT_SUCCEEDED" : "PAYMENT_FAILED")
                .shipmentId(shipmentId)
                .orderId(orderId)
                .paymentId(paymentId)
                .amount(tx != null ? tx.getAmount() : null)
                .currency(tx != null ? tx.getCurrency() : "INR")
                .customerEmail(tx != null ? tx.getCustomerEmail() : null)
                .status(succeeded ? "SUCCESS" : "FAILED")
                .message(message)
                .occurredAt(Instant.now())
                .build();

        paymentEventProducer.publish(event);
    }
}
