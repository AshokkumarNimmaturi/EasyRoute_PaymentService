package com.logistics.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.logistics.payment.dto.PaymentEvent;
import com.logistics.payment.dto.PaymentVerifyRequest;
import com.logistics.payment.dto.PaymentVerifyResponse;
import com.logistics.payment.entity.PaymentTransaction;
import com.logistics.payment.repository.PaymentTransactionRepository;
import com.logistics.payment.service.PaymentEventProducer;
import com.logistics.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentKafkaFlowTests {

    @Mock
    private PaymentTransactionRepository transactionRepository;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private PaymentService paymentService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        PaymentEventProducer producer = new PaymentEventProducer(kafkaTemplate, objectMapper);
        ReflectionTestUtils.setField(producer, "paymentEventsTopic", "payment-events");

        paymentService = new PaymentService();
        ReflectionTestUtils.setField(paymentService, "razorpayKeyId", "rzp_test_placeholder");
        ReflectionTestUtils.setField(paymentService, "razorpayKeySecret", "dummy_secret");
        ReflectionTestUtils.setField(paymentService, "razorpayWebhookSecret", "dummy_webhook_secret");
        ReflectionTestUtils.setField(paymentService, "transactionRepository", transactionRepository);
        ReflectionTestUtils.setField(paymentService, "paymentEventProducer", producer);
    }

    @Test
    void verifyPaymentPublishesPaymentSucceededEventToKafka() throws Exception {
        String shipmentId = UUID.randomUUID().toString();
        PaymentTransaction tx = PaymentTransaction.builder()
                .orderId("order_mock_1")
                .amount(BigDecimal.valueOf(500))
                .currency("INR")
                .customerEmail("cust@example.com")
                .status("CREATED")
                .build();

        when(transactionRepository.findByOrderId("order_mock_1")).thenReturn(Optional.of(tx));
        when(transactionRepository.save(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        when(kafkaTemplate.send(eq("payment-events"), eq(shipmentId), any(String.class)))
                .thenReturn(new CompletableFuture<>());

        PaymentVerifyRequest req = PaymentVerifyRequest.builder()
                .shipmentId(shipmentId)
                .razorpayOrderId("order_mock_1")
                .razorpayPaymentId("pay_mock_1")
                .razorpaySignature("mock_signature")
                .build();

        PaymentVerifyResponse resp = paymentService.verifyPayment(req);
        assertTrue(resp.isVerified());

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq("payment-events"), eq(shipmentId), payloadCaptor.capture());

        PaymentEvent published = objectMapper.readValue(payloadCaptor.getValue(), PaymentEvent.class);
        assertEquals("PAYMENT_SUCCEEDED", published.getEventType());
        assertEquals("SUCCESS", published.getStatus());
        assertEquals(shipmentId, published.getShipmentId());
        assertEquals("order_mock_1", published.getOrderId());
        assertEquals("pay_mock_1", published.getPaymentId());
    }

    @Test
    void razorpayWebhookUpdatesTransactionAndPublishesKafkaEvent() throws Exception {
        String shipmentId = UUID.randomUUID().toString();
        PaymentTransaction tx = PaymentTransaction.builder()
                .shipmentId(shipmentId)
                .orderId("order_hook_1")
                .amount(BigDecimal.valueOf(750))
                .currency("INR")
                .customerEmail("hook@example.com")
                .status("CREATED")
                .build();

        when(transactionRepository.findByOrderId("order_hook_1")).thenReturn(Optional.of(tx));
        when(transactionRepository.save(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        when(kafkaTemplate.send(eq("payment-events"), eq(shipmentId), any(String.class)))
                .thenReturn(new CompletableFuture<>());

        String webhookJson = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_hook_1",
                        "order_id": "order_hook_1"
                      }
                    }
                  }
                }
                """;

        boolean accepted = paymentService.processWebhook(webhookJson, "mock_webhook_signature");
        assertTrue(accepted);
        assertEquals("SUCCESS", tx.getStatus());

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq("payment-events"), eq(shipmentId), payloadCaptor.capture());

        PaymentEvent published = objectMapper.readValue(payloadCaptor.getValue(), PaymentEvent.class);
        assertEquals("PAYMENT_SUCCEEDED", published.getEventType());
        assertEquals("pay_hook_1", published.getPaymentId());
    }
}
