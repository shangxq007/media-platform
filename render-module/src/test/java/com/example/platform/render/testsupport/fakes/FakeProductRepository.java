package com.example.platform.render.testsupport.fakes;

import com.example.platform.render.domain.product.Product;
import com.example.platform.render.infrastructure.product.ProductRepository;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory fake for {@link ProductRepository}.
 *
 * <p>Provides real repository semantics without jOOQ or database.
 * Used by fake-based smoke/integration tests.</p>
 */
public class FakeProductRepository extends ProductRepository {

    private final Map<String, Product> store = new ConcurrentHashMap<>();

    public FakeProductRepository() { super(); }

    @Override
    public Product save(Product p) {
        String id = p.productId() != null ? p.productId() : "prod-" + UUID.randomUUID();
        Product saved = new Product(id, p.tenantId(), p.projectId(), p.ownerAssetId(),
                p.productType(), p.representationKind(), p.producerType(), p.producerId(),
                p.sourceTimelineRevisionId(), p.status(), p.storageReferenceId(),
                p.checksum(), p.contentHash(), p.mimeType(), p.version(),
                p.metadataJson(), p.createdAt(), p.updatedAt());
        store.put(id, saved);
        return saved;
    }

    @Override
    public Optional<Product> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    /** Convenience: number of stored products. */
    public int size() { return store.size(); }
}
