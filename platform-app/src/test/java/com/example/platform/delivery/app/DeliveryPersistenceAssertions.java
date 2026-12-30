package com.example.platform.delivery.app;

import com.example.platform.delivery.app.DeliveryRecord;
import com.example.platform.delivery.infrastructure.DeliveryRepository;
import java.time.OffsetDateTime;
import static org.junit.jupiter.api.Assertions.*;
import org.jooq.DSLContext;

public final class DeliveryPersistenceAssertions {
    private DeliveryPersistenceAssertions() {}
    public interface Transaction { void accept(java.util.function.Supplier<Object> action) throws Exception; }
    private static DeliveryRecord record(String id,String tenant,String project,String job,String artifact) {
        return new DeliveryRecord(id,tenant,project,job,artifact,"key","a".repeat(64),"requester",OffsetDateTime.now());
    }

    public static void accept(DSLContext db) {
        assertTrue(new DeliveryRepository(db).insert(
                record("delivery-a","tenant-a","project-a","job-a","artifact-a")));
    }

    public static void uniqueAndImmutable(DSLContext db) {
        var repo=new DeliveryRepository(db);
        accept(db);
        assertFalse(repo.insert(record("delivery-repeat","tenant-a","project-a","job-a","artifact-a")));
        assertEquals("delivery-a",repo.byKey("tenant-a","project-a","key").orElseThrow().id());
        assertTrue(repo.find("tenant-b","project-b","delivery-a").isEmpty());
        assertThrows(RuntimeException.class,()->db.execute("update publication.delivery set artifact_id='other' where id='delivery-a'"));
        assertThrows(RuntimeException.class,()->db.execute("delete from publication.delivery where id='delivery-a'"));
        assertEquals("artifact-a",repo.find("tenant-a","project-a","delivery-a").orElseThrow().artifactId());
    }

    public static void crossScopeAndRollback(DSLContext db, Transaction tx) {
        var repo=new DeliveryRepository(db);
        assertThrows(RuntimeException.class,()->repo.insert(record("cross","tenant-b","project-b","job-b","artifact-a")));
        assertThrows(RuntimeException.class,()->tx.accept(()->{repo.insert(record("rolled-back","tenant-a","project-a","job-a","artifact-a"));throw new IllegalStateException("bounded transaction interruption");}));
    }
}
