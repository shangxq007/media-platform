package com.example.platform.storage;

import com.example.platform.storage.api.*;
import com.example.platform.storage.app.*;
import com.example.platform.storage.app.identity.*;
import com.example.platform.storage.domain.*;
import com.example.platform.storage.domain.identity.*;
import com.example.platform.storage.infrastructure.*;
import com.example.platform.storage.infrastructure.identity.*;
import java.nio.file.Path;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import static org.mockito.Mockito.spy;

/** Real local storage and recovery. Only the physical test backend is spied. */
public final class OutputRecoveryFixture {
    private OutputRecoveryFixture() {}

    public static Class<? extends RuntimeException> issuanceConflict() {
        return StorageIssuanceConflictException.class;
    }

    public static BlobStorage local(Path root) {
        return new LocalFsStorageProvider(root.toString());
    }

    public static BlobStorage install(AnnotationConfigApplicationContext context, Path root) {
        context.registerBean(CanonicalStorageObjectIdAllocator.class);
        context.registerBean(JdbcStorageWriteIntentRepository.class);
        context.registerBean(JdbcStorageObjectAuthorityRepository.class);
        context.registerBean(CanonicalStorageWriteIntentRecoveryService.class);
        context.registerBean(StorageReferenceRepository.class);
        var backend = spy(new LocalFsStorageProvider(root.toString()));
        context.registerBean(BlobStorage.class,()->backend);
        context.registerBean(StorageOutputService.class,()->new StorageOutputService(backend,
            context.getBean(StorageWriteIntentRecovery.class),context.getBean(StorageObjectAuthorityRepository.class),
            context.getBean(StorageReferenceStore.class),root.toString(),new OutputStorageProperties(),new com.example.platform.storage.infrastructure.StorageS3Properties()));
        context.registerBean(StorageFileService.class,()->new StorageFileService(backend,context.getBean(StorageReferenceStore.class),
                root.toString(),context.getBean(StorageWriteIntentRecovery.class),context.getBean(StorageObjectAuthorityRepository.class),new StorageS3Properties()));
        return backend;
    }
}
