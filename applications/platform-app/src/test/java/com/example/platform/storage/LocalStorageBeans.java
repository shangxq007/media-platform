package com.example.platform.storage;

import com.example.platform.storage.api.StorageReferenceStore;
import com.example.platform.storage.api.StorageWriteIntentRecovery;
import com.example.platform.storage.api.VerifiedStorageRead;
import com.example.platform.storage.app.OutputStorageProperties;
import com.example.platform.storage.app.StorageOutputService;
import com.example.platform.storage.app.VerifiedStorageReadService;
import com.example.platform.storage.app.identity.CanonicalStorageWriteIntentRecoveryService;
import com.example.platform.storage.app.identity.StorageObjectAuthorityRepository;
import com.example.platform.storage.app.identity.StorageWriteIntentRepository;
import com.example.platform.storage.domain.BlobStorage;
import com.example.platform.storage.domain.identity.CanonicalStorageObjectIdAllocator;
import com.example.platform.storage.infrastructure.LocalFsStorageProvider;
import com.example.platform.storage.infrastructure.StorageReferenceRepository;
import com.example.platform.storage.infrastructure.StorageS3Properties;
import com.example.platform.storage.infrastructure.identity.JdbcStorageObjectAuthorityRepository;
import com.example.platform.storage.infrastructure.identity.JdbcStorageWriteIntentRepository;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.jooq.DSLContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/** Explicitly imported by the source read integration test. */
public class LocalStorageBeans {
    @Bean CanonicalStorageObjectIdAllocator allocator() {
        return new CanonicalStorageObjectIdAllocator();
    }
    @Bean StorageObjectAuthorityRepository objectRepository(JdbcTemplate template) {
        return new JdbcStorageObjectAuthorityRepository(template);
    }
    @Bean StorageWriteIntentRepository intentRepository(JdbcTemplate template) {
        return new JdbcStorageWriteIntentRepository(template);
    }
    @Bean StorageWriteIntentRecovery recovery(CanonicalStorageObjectIdAllocator allocator,
            StorageWriteIntentRepository intents, StorageObjectAuthorityRepository objects, Clock clock) {
        return new CanonicalStorageWriteIntentRecoveryService(allocator, intents, objects, clock);
    }
    @Bean StorageReferenceStore references(DSLContext dsl) {
        return new StorageReferenceRepository(dsl);
    }
    @Bean BlobStorage blobStorage(Path storageRoot) {
        return new LocalFsStorageProvider(storageRoot.toString());
    }
    @Bean OutputStorageProperties outputStorageProperties() { return new OutputStorageProperties(); }
    @Bean StorageS3Properties storageS3Properties() { return new StorageS3Properties(); }
    @Bean StorageOutputService storageOutputService(BlobStorage blobs, StorageWriteIntentRecovery recovery,
            StorageObjectAuthorityRepository objects, StorageReferenceStore references,
            OutputStorageProperties properties, StorageS3Properties s3, Path storageRoot) {
        return new StorageOutputService(blobs, recovery, objects, references,
                storageRoot.toString(), properties, s3);
    }
    @Bean VerifiedStorageRead verifiedStorageRead() {
        return new VerifiedStorageReadService(List.of());
    }
}
