package com.example.platform.billing.usage;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.example.platform.usage.api.ObservedRuntimeUsage;
import org.junit.jupiter.api.Test;

class UsageRecordTest {

    @Test
    void legacyUsageRecordHasNoFactoryOrWriter() {
        org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.example.platform.billing.usage.UsageRecord"));
    }

    @Test
    void operationalAndBillableTypesRemainDistinct() {
        assertFalse(BillableUsage.class.isAssignableFrom(ObservedRuntimeUsage.class));
        assertFalse(ObservedRuntimeUsage.class.isAssignableFrom(BillableUsage.class));
    }
}
