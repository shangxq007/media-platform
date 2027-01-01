package com.example.platform.storage.infrastructure;

import com.example.platform.storage.domain.identity.CanonicalStorageObjectIdAllocator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({StorageS3Properties.class, com.example.platform.storage.app.OutputStorageProperties.class})
@org.springframework.modulith.NamedInterface("infrastructure")
public class StorageModuleConfiguration {

    @Bean
    CanonicalStorageObjectIdAllocator canonicalStorageObjectIdAllocator() {
        return new CanonicalStorageObjectIdAllocator();
    }
}
