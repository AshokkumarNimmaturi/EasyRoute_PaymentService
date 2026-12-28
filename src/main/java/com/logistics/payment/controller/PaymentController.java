package com.logistics.payment.controller;

import com.logistics.payment.dto.PaymentOrderRequest;
import com.logistics.payment.dto.PaymentOrderResponse;
import com.logistics.payment.dto.PaymentVerifyRequest;
import com.logistics.payment.dto.PaymentVerifyResponse;
import com.logistics.payment.service.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);

    @Autowired
    private PaymentService paymentService;

    // Simulation code: 200 (normal), 503 (service unavailable), 504 (timeout), 500 (server crash)
    private final AtomicInteger simulatedStatusCode = new AtomicInteger(200);

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> healthCheck() {
        Map<String, Object> body = new HashMap<>();
        body.put("service", "PAYMENT-SERVICE");
        body.put("status", "UP");
        body.put("simulatedMode", simulatedStatusCode.get());
        body.put("timestamp", System.currentTimeMillis());
        return ResponseEntity.ok(body);
    }

    /**
     * Endpoint to create payment orders.
     * Respects simulated outage mode to test interview scenarios.
     */
    @PostMapping("/create-order")
    public ResponseEntity<?> createOrder(@RequestBody PaymentOrderRequest request) {
        int simulation = simulatedStatusCode.get();

        // 1. Simulate Outage Scenario (Interview Scenario 1)
        if (simulation == 503) {
            log.warn("[SIMULATION] Returning HTTP 503 Service Unavailable");
            Map<String, Object> errorBody = new HashMap<>();
            errorBody.put("timestamp", System.currentTimeMillis());
            errorBody.put("status", 503);
            errorBody.put("error", "Service Unavailable");
            errorBody.put("message", "Payment Gateway is temporarily down for maintenance. Please retry later.");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(errorBody);
        } else if (simulation == 504) {
            log.warn("[SIMULATION] Simulating 504 Gateway Timeout (sleeping 5s)");
            try {
                Thread.sleep(5000);
            } catch (InterruptedException ignored) {}
            Map<String, Object> errorBody = new HashMap<>();
            errorBody.put("status", 504);
            errorBody.put("error", "Gateway Timeout");
            errorBody.put("message", "Payment service timed out while reaching bank gateway.");
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(errorBody);
        } else if (simulation == 500) {
            log.warn("[SIMULATION] Returning HTTP 500 Internal Server Error");
            Map<String, Object> errorBody = new HashMap<>();
            errorBody.put("status", 500);
            errorBody.put("error", "Internal Server Error");
            errorBody.put("message", "Payment gateway crashed unexpectedly.");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(errorBody);
        }

        // 2. Normal Flow
        try {
            PaymentOrderResponse response = paymentService.createOrder(request);
            return ResponseEntity.status(HttpStatus.CREATED).body(response);
        } catch (DataIntegrityViolationException e) {
            if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank()) {
                try {
                    PaymentOrderResponse response = paymentService.createOrder(request);
                    return ResponseEntity.status(HttpStatus.CREATED).body(response);
                } catch (IllegalStateException conflict) {
                    return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                            "status", 409,
                            "error", "Idempotency Conflict",
                            "message", conflict.getMessage()
                    ));
                }
            }
            Map<String, Object> errorBody = new HashMap<>();
            errorBody.put("status", 409);
            errorBody.put("error", "Conflict");
            errorBody.put("message", e.getMessage());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(errorBody);
        } catch (IllegalStateException e) {
            Map<String, Object> errorBody = new HashMap<>();
            errorBody.put("status", 409);
            errorBody.put("error", "Idempotency Conflict");
            errorBody.put("message", e.getMessage());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(errorBody);
        } catch (Exception e) {
            Map<String, Object> errorBody = new HashMap<>();
            errorBody.put("status", 500);
            errorBody.put("error", "Order Creation Failed");
            errorBody.put("message", e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(errorBody);
        }
    }

    @PostMapping("/verify")
    public ResponseEntity<PaymentVerifyResponse> verifyPayment(@RequestBody PaymentVerifyRequest request) {
        PaymentVerifyResponse response = paymentService.verifyPayment(request);
        if (response.isVerified()) {
            return ResponseEntity.ok(response);
        } else {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
        }
    }

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, Object>> handleRazorpayWebhook(
            @RequestBody String rawPayload,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        boolean accepted = paymentService.processWebhook(rawPayload, signature);
        if (!accepted) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("accepted", false, "message", "Invalid webhook signature"));
        }
        return ResponseEntity.ok(Map.of("accepted", true, "message", "Webhook processed"));
    }

    /**
     * Interview Testing Tool:
     * Toggle outage status codes: 200 (normal), 503 (down), 504 (timeout), 500 (crash)
     */
    @PostMapping("/simulate/{statusCode}")
    public ResponseEntity<Map<String, Object>> setSimulatedStatusCode(@PathVariable int statusCode) {
        simulatedStatusCode.set(statusCode);
        log.info("[SIMULATION CONTROLLER] Set simulated status code to: {}", statusCode);

        Map<String, Object> result = new HashMap<>();
        result.put("simulatedStatusCode", statusCode);
        result.put("message", statusCode == 200
                ? "Payment service running normally (HTTP 200)"
                : "Payment service outage simulation activated: HTTP " + statusCode);
        return ResponseEntity.ok(result);
    }
}

