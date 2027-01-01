package com.example.platform.billing.usage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.usage.api.OperationRef;
import com.example.platform.usage.api.ProviderRef;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ProviderCostObservationTest {
    @Test
    void integralMinorUnitsMustFitTheLedgerColumnWithoutRounding() {
        assertEquals(BigDecimal.valueOf(Long.MAX_VALUE), cost("9223372036854775807").amountMinor());
        assertThrows(ArithmeticException.class, () -> cost("9223372036854775808"));
        assertThrows(IllegalArgumentException.class, () -> cost("2.5"));
    }

    private static ProviderCostObservation cost(String amount) {
        return ProviderCostObservation.record("tenant", null, null, OperationRef.of("operation"),
                null, new ProviderRef("provider"), "render", new BigDecimal(amount), "USD",
                CostType.REPORTED, "runtime", Instant.EPOCH, null, "key");
    }
}
