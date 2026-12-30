package com.example.platform.identity.app;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.identity.domain.Tenant;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TenantRepositoryTest extends IdentityPostgresFixture {

    private TenantRepository repository;

    @BeforeEach
    void setUp() {
        repository = new TenantRepository(dsl);
    }

    @Test
    void saveAndFindById() {
        Tenant tenant = new Tenant("ten_abc123", "Acme Corp", Tenant.TenantStatus.ACTIVE, Instant.now());
        repository.save(tenant);

        Optional<Tenant> found = repository.findById("ten_abc123");
        assertTrue(found.isPresent());
        assertEquals("Acme Corp", found.get().name());
        assertEquals(Tenant.TenantStatus.ACTIVE, found.get().status());
    }

    @Test
    void findByIdReturnsEmptyForUnknown() {
        Optional<Tenant> found = repository.findById("ten_nonexistent");
        assertTrue(found.isEmpty());
    }

    @Test
    void findAllReturnsAllTenants() {
        repository.save(new Tenant("ten_1", "Tenant A", Tenant.TenantStatus.ACTIVE, Instant.now()));
        repository.save(new Tenant("ten_2", "Tenant B", Tenant.TenantStatus.SUSPENDED, Instant.now()));

        List<Tenant> all = repository.findAll();
        assertEquals(2, all.size());
    }

    @Test
    void findAllReturnsEmptyWhenNoTenants() {
        List<Tenant> all = repository.findAll();
        assertTrue(all.isEmpty());
    }
}
