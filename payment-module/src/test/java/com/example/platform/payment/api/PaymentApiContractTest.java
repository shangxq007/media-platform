package com.example.platform.payment.api;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.payment.domain.RefundPaymentCommand;
import com.example.platform.payment.domain.VerifyPaymentCommand;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaymentApiContractTest {
    @Test
    void confirmationIsReferenceOnlyAndCarriesScopedCommandMetadata() {
        var names = fields(VerifyPaymentCommand.class);
        assertFalse(names.contains("payload"));
        assertFalse(names.contains("rawPayload"));
        assertTrue(names.containsAll(List.of("principal", "transactionId", "providerCode", "providerReference",
                "expectedVersion", "idempotencyKey", "source", "reason", "traceId", "occurredAt")));
        assertTrue(fields(PrincipalRef.class).containsAll(List.of(
                "tenantId", "principalType", "principalId", "workspaceId", "organizationId")));
    }

    @Test
    void refundApiCarriesExactMoneyIdentityAndCas() {
        var names = fields(RefundPaymentCommand.class);
        assertTrue(names.containsAll(List.of("principal", "transactionId", "amount",
                "originalCaptureReference", "expectedVersion", "idempotencyKey")));
        assertTrue(fields(Money.class).containsAll(List.of("amountMinor", "currency")));
        assertTrue(Arrays.stream(RefundPaymentCommand.class.getRecordComponents())
                .anyMatch(field -> field.getName().equals("amount") && field.getType() == Money.class));
    }

    private static List<String> fields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents()).map(component -> component.getName()).toList();
    }
}
