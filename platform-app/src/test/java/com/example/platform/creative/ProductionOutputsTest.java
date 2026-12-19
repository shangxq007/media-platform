package com.example.platform.creative;

import com.example.platform.creative.ProductionOutputs.Intent;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class ProductionOutputsTest {
    @Test void reconcileOnlyTheReservedOperation() {
        var first=new Intent("owner",UUID.randomUUID(),UUID.randomUUID(),"");
        var original=first.operation().toString();
        var committed=first.accepted(original,"job-1");
        assertEquals(first.reservation(),committed.reservation());
        assertSame(committed,committed.accepted(original,"job-1"));
        assertThrows(ResponseStatusException.class,()->committed.accepted(original,"job-2"));
        var retry=new Intent("owner",UUID.randomUUID(),UUID.randomUUID(),"");
        assertThrows(ResponseStatusException.class,()->retry.accepted(original,"job-1"));
        var winner=retry.accepted(retry.operation().toString(),"job-2");
        var stale=assertThrows(ResponseStatusException.class,()->winner.accepted(original,"job-1"));
        assertEquals(409,stale.getStatusCode().value());
        assertEquals("job-2",winner.job());
    }
}
