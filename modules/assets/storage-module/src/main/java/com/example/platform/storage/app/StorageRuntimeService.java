package com.example.platform.storage.app;

import com.example.platform.storage.contract.StorageReference;
import com.example.platform.storage.infrastructure.StorageReferenceRepository;
import com.example.platform.storage.infrastructure.S3ObjectMaterializer;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Central service for StorageReference management and materialization.
 *
 * <p>Materialization supports both local and S3-compatible storage:
 * <ul>
 *   <li>LOCAL: verifies file exists on filesystem, returns absolute path</li>
 *   <li>S3-compatible: downloads object to temp file via S3ObjectMaterializer</li>
 * </ul>
 *
 * <p>Architecture boundaries:
 * <ul>
 *   <li>No signed URLs persisted or exposed</li>
 *   <li>No bucket/key exposed in public API</li>
 *   <li>Local paths only returned to internal runtime code</li>
 * </ul>
 */
@Service
public class StorageRuntimeService implements com.example.platform.storage.api.StorageRuntime {

    private static final Logger log = LoggerFactory.getLogger(StorageRuntimeService.class);
    private final StorageReferenceRepository repo;
    private final S3ObjectMaterializer s3Materializer;

    public StorageRuntimeService(StorageReferenceRepository repo,
                                  ObjectProvider<S3ObjectMaterializer> s3MaterializerProvider) {
        this.repo = repo;
        this.s3Materializer = s3MaterializerProvider.getIfAvailable();
    }

    @Transactional
    public StorageReference register(StorageReference ref) {
        var saved = repo.save(ref);
        log.info("Storage reference registered: id={}", saved.storageReferenceId());
        return saved;
    }

    /**
     * Find a StorageReference by ID.
     */
    public Optional<StorageReference> find(String storageReferenceId) {
        return repo.findById(storageReferenceId);
    }

    /**
     * Materialize a StorageReference to a local file path.
     */
    public Optional<String> materialize(String storageReferenceId) {
        var ref = repo.findById(storageReferenceId);
        if (ref.isEmpty()) {
            log.warn("Storage reference not found: {}", storageReferenceId);
            return Optional.empty();
        }

        var storageRef = ref.get();
        String type = storageRef.providerType();
        if (s3Materializer != null && ("S3".equals(type) || "S3_COMPATIBLE".equals(type)
                || "OBJECT_STORAGE".equals(type))) {
            var result = s3Materializer.materialize(
                storageRef.rootPath(),
                storageRef.relativePath(),
                storageRef.checksum()
            );
            return result.map(value -> value.localPath().toString());
        }
        if (!"LOCAL".equals(storageRef.providerType()) && !"localFsStorageProvider".equals(storageRef.providerType())) {
            return Optional.empty(); // unavailable/unsupported remote storage is never interpreted as local
        }

        // Local storage verification
        var localPath = java.nio.file.Path.of(storageRef.absolutePath());
        if (java.nio.file.Files.exists(localPath)) {
            return Optional.of(localPath.toString());
        }

        log.warn("Local file unavailable for reference {}", storageReferenceId);
        return Optional.empty();
    }

    /**
     * Verify checksum of a stored file.
     */
    public boolean verifyChecksum(String storageReferenceId) {
        var ref = repo.findById(storageReferenceId);
        if (ref.isEmpty()) {
            return false;
        }
        var storageRef = ref.get();
        if (!"LOCAL".equals(storageRef.providerType()) && !"localFsStorageProvider".equals(storageRef.providerType())) {
            return false;
        }
        if (storageRef.checksum() == null || storageRef.checksum().isBlank()) {
            return true; // No checksum to verify
        }
        var localPath = java.nio.file.Path.of(storageRef.absolutePath());
        if (!java.nio.file.Files.exists(localPath)) {
            return false;
        }
        try (var input = java.nio.file.Files.newInputStream(localPath)) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            var buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            return java.util.HexFormat.of().formatHex(digest.digest()).equals(storageRef.checksum());
        } catch (Exception e) {
            log.error("Checksum verification failed for reference {}", storageReferenceId);
            return false;
        }
    }
}
