package com.example.platform.render.api;

import com.example.platform.render.domain.product.Product;
import com.example.platform.render.infrastructure.product.ProductRepository;
import org.springframework.context.ApplicationContext;
import java.util.Optional;
import java.util.List;

/** Inspect durable product identity. */
public final class ProductEvidence {
    private final ProductRepository products;
    private ProductEvidence(ProductRepository products) { this.products = products; }

    public static ProductEvidence existing(ApplicationContext context) {
        return new ProductEvidence(context.getBean(ProductRepository.class));
    }

    public Optional<Product> findById(String id) { return products.findById(id); }
    public List<Product> findByAsset(String id) { return products.findByAsset(id); }
}
