package com.example.platform.render.api;

import com.example.platform.render.domain.product.Product;
import com.example.platform.render.infrastructure.product.ProductRepository;
import com.example.platform.render.infrastructure.product.ProductDependencyRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.ApplicationContext;
import org.jooq.DSLContext;
import java.util.Optional;
import java.util.List;
import static org.mockito.Mockito.*;

/** Inspect durable product identity and inject the post-insert fault at its owner. */
public final class ProductEvidence {
    private ProductRepository products;
    private ProductEvidence(ProductRepository products) { this.products = products; }

    public static ProductEvidence existing(ApplicationContext context) {
        return new ProductEvidence(context.getBean(ProductRepository.class));
    }

    public static ProductEvidence install(AnnotationConfigApplicationContext context) {
        var evidence = new ProductEvidence(null);
        context.registerBean(ProductRepository.class, () -> {
            evidence.products = spy(new ProductRepository(context.getBean(DSLContext.class)));
            return evidence.products;
        });
        context.registerBean(ProductDependencyRepository.class);
        return evidence;
    }

    public Optional<Product> findById(String id) { return products.findById(id); }
    public List<Product> findByAsset(String id) { return products.findByAsset(id); }
    public void reset() { org.mockito.Mockito.reset(products); }
    public void failAfterReady() {
        doAnswer(call->{var accepted=call.callRealMethod();
            if(((com.example.platform.render.domain.product.Product)call.getArgument(0)).status()==com.example.platform.render.domain.product.ProductStatus.READY)
                throw new IllegalStateException("after real READY insert");return accepted;
        }).when(products).save(any());
    }
}
