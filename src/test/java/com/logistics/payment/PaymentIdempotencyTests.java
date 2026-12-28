package com.logistics.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.logistics.payment.dto.PaymentOrderRequest;
import com.logistics.payment.dto.PaymentOrderResponse;
import com.logistics.payment.entity.PaymentTransaction;
import com.logistics.payment.repository.PaymentTransactionRepository;
import com.logistics.payment.service.PaymentEventProducer;
import com.logistics.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentIdempotencyTests {

    @Mock
    private PaymentTransactionRepository transactionRepository;
    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        PaymentEventProducer producer = new PaymentEventProducer(kafkaTemplate, objectMapper);
        paymentService = new PaymentService();
        ReflectionTestUtils.setField(paymentService, "razorpayKeyId", "rzp_test_placeholder");
        ReflectionTestUtils.setField(paymentService, "razorpayKeySecret", "dummy_secret");
        ReflectionTestUtils.setField(paymentService, "razorpayWebhookSecret", "dummy_webhook_secret");
        ReflectionTestUtils.setField(paymentService, "transactionRepository", transactionRepository);
        ReflectionTestUtils.setField(paymentService, "paymentEventProducer", producer);
    }

    @Test
    void returnsCachedOrderWhenIdempotencyKeyAndPayloadMatch() {
        PaymentTransaction existing = PaymentTransaction.builder()
                .shipmentId("ship-1")
                .orderId("order_cached_1")
                .amount(BigDecimal.valueOf(500.00))
                .currency("INR")
                .customerEmail("cust@example.com")
                .status("CREATED")
                .idempotencyKey("idemp_1")
                .build();

        when(transactionRepository.findByIdempotencyKey("idemp_1")).thenReturn(Optional.of(existing));

        PaymentOrderRequest req = PaymentOrderRequest.builder()
                .shipmentId("ship-1")
                .amount(BigDecimal.valueOf(500))
                .currency("INR")
                .customerEmail("cust@example.com")
                .idempotencyKey("idemp_1")
                .build();

        PaymentOrderResponse resp = paymentService.createOrder(req);

        assertEquals("CACHED_IDEMPOTENT", resp.getStatus());
        assertEquals("order_cached_1", resp.getOrderId());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void throwsConflictWhenIdempotencyKeyReusedWithDifferentAmount() {
        PaymentTransaction existing = PaymentTransaction.builder()
                .shipmentId("ship-1")
                .orderId("order_cached_1")
                .amount(BigDecimal.valueOf(500))
                .currency("INR")
                .customerEmail("cust@example.com")
                .status("CREATED")
                .idempotencyKey("idemp_1")
                .build();

        when(transactionRepository.findByIdempotencyKey("idemp_1")).thenReturn(Optional.of(existing));

        PaymentOrderRequest req = PaymentOrderRequest.builder()
                .shipmentId("ship-1")
                .amount(BigDecimal.valueOf(999))
                .currency("INR")
                .customerEmail("cust@example.com")
                .idempotencyKey("idemp_1")
                .build();

        assertThrows(IllegalStateException.class, () -> paymentService.createOrder(req));
    }
}
