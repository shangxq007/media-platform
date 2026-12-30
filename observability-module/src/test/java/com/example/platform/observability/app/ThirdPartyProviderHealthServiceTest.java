package com.example.platform.observability.app;

import com.example.platform.observability.domain.*;
import com.example.platform.auditcontract.api.AuditPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ThirdPartyProviderHealthServiceTest {

    private ThirdPartyProviderHealthService service;

    @BeforeEach
    void setUp() {
        AuditPort auditPort = mock(AuditPort.class);
        service = new ThirdPartyProviderHealthService(auditPort);
    }

    @Test
    void shouldInitializeAllMonitoredProviders() {
        assertFalse(service.getHealthSummary().containsKey("payment-provider"));
        assertNull(service.getSlaMetric("payment-provider"));
        assertNotNull(service.getSlaMetric("notification-provider"));
        for (String provider : ThirdPartyProviderHealthService.MONITORED_PROVIDERS) {
            ProviderSlaMetric sla = service.getSlaMetric(provider);
            assertNotNull(sla, "SLA metric should exist for " + provider);
            ProviderCircuitBreakerState cb = service.getCircuitBreaker(provider);
            assertNotNull(cb, "Circuit breaker should exist for " + provider);
            assertNull(cb.lastSuccessAt());
            assertFalse(sla.isHealthy());
            assertEquals("UNKNOWN", sla.healthStatus());
            var summary = (java.util.Map<?, ?>) service.getHealthSummary().get(provider);
            assertEquals("UNKNOWN", summary.get("healthStatus"));
            assertFalse(summary.containsKey("successRate"));
            assertFalse(summary.containsKey("failureRate"));
        }
    }

    @Test
    void shouldRecordSuccessfulRequest() {
        service.recordProviderResult("javacv", true, 100, 0.01);
        ProviderSlaMetric sla = service.getSlaMetric("javacv");
        assertNotNull(sla);
        assertEquals(1.0, sla.successRate());
        assertEquals("HEALTHY", sla.healthStatus());
        service.recordProviderResult("javacv", false, 300, 0.01);
        assertEquals(200.0, service.getSlaMetric("javacv").avgLatencyMs());
        assertEquals(0.5, service.getSlaMetric("javacv").successRate());
    }

    @Test
    void shouldRecordFailedRequest() {
        for (int i = 0; i < 15; i++) {
            service.recordProviderResult("javacv", false, 5000, 0.01);
        }
        ProviderSlaMetric sla = service.getSlaMetric("javacv");
        assertNotNull(sla);
        assertTrue(sla.successRate() < 0.5);
    }

    @Test
    void shouldOpenCircuitAfterFailures() {
        for (int i = 0; i < 20; i++) {
            service.recordProviderResult("javacv", false, 5000, 0.01);
        }
        ProviderCircuitBreakerState cb = service.getCircuitBreaker("javacv");
        assertNotNull(cb);
        assertTrue(cb.isCircuitOpen());
    }

    @Test
    void shouldUpdateUsageMetrics() {
        service.recordProviderResult("javacv", true, 100, 0.05);
        service.recordProviderResult("javacv", true, 200, 0.03);
        ProviderUsageMetric usage = service.getUsageMetric("javacv");
        assertNotNull(usage);
        assertEquals(2, usage.requestCount());
    }

    @Test
    void shouldReportIncident() {
        ProviderIncidentRecord incident = service.reportIncident(
                "javacv", ProviderIncidentRecord.SEVERITY_MAJOR,
                "High latency detected", "P99 latency exceeded 5s");
        assertNotNull(incident);
        assertEquals("javacv", incident.providerKey());
        assertEquals(ProviderIncidentRecord.STATUS_OPEN, incident.status());
    }

    @Test
    void shouldResolveIncident() {
        ProviderIncidentRecord incident = service.reportIncident(
                "javacv", ProviderIncidentRecord.SEVERITY_MINOR,
                "Brief outage", "Service briefly unavailable");
        ProviderIncidentRecord resolved = service.resolveIncident(incident.incidentId());
        assertNotNull(resolved);
        assertEquals(ProviderIncidentRecord.STATUS_RESOLVED, resolved.status());
        assertNotNull(resolved.resolvedAt());
    }

    @Test
    void shouldGetActiveIncidents() {
        service.recordProviderResult("javacv", true, 100, 0.01);
        var active = service.getActiveIncidents();
        assertNotNull(active);
    }

    @Test
    void shouldGetHealthSummary() {
        service.recordProviderResult("javacv", true, 100, 0.01);
        var summary = service.getHealthSummary();
        assertNotNull(summary);
        assertTrue(summary.containsKey("javacv"));
    }

    @Test
    void shouldNotEmitEventForHealthyProvider() {
        service.recordProviderResult("javacv", true, 100, 0.01);
    }
}
