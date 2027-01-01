package com.example.platform.datasource;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

@Configuration
@EnableConfigurationProperties(AppDataSourceProperties.class)
public class DataSourceConfiguration {

    @Bean
    public NamedDataSourceRegistry namedDataSourceRegistry(AppDataSourceProperties properties) {
        Map<String, DataSource> map = new LinkedHashMap<>();
        properties.getSources().forEach((name, spec) -> {
            if ("jdbc".equalsIgnoreCase(spec.getKind())) {
                DriverManagerDataSource ds = new DriverManagerDataSource();
                ds.setUrl(spec.getUrl());
                ds.setUsername(spec.getUsername());
                ds.setPassword(spec.getPassword());
                map.put(name, ds);
            }
        });
        return new NamedDataSourceRegistry(map);
    }

    @Bean
    public DslContextRegistry dslContextRegistry(NamedDataSourceRegistry registry, AppDataSourceProperties properties) {
        Map<String, DSLContext> map = new LinkedHashMap<>();
        registry.all().forEach((name, ds) -> {
            map.put(name, DSL.using(ds, SQLDialect.POSTGRES));
        });
        return new DslContextRegistry(map);
    }

    @Bean
    @org.springframework.context.annotation.Primary
    @ConditionalOnMissingBean(name = "dslContext")
    public DSLContext dslContext(DataSource dataSource, org.springframework.transaction.PlatformTransactionManager manager) throws java.sql.SQLException {
        // GCR-2 T7 (PIN_REGISTRATION_FAILURE_ROLLBACK_V1): jOOQ must participate in
        // Spring-managed transactions (@Transactional rollback). A bare DataSource
        // hands jOOQ an untracked connection that commits independently of the
        // surrounding transaction — a pin-persistence failure would NOT roll back
        // the revision insert. TransactionAwareDataSourceProxy binds jOOQ
        // connections to the active Spring transaction when one exists.
        var config = new org.jooq.impl.DefaultConfiguration();
        config.set(new TransactionAwareDataSourceProxy(dataSource));
        config.set(SQLDialect.POSTGRES);
        config.set(new org.jooq.conf.Settings().withRenderNameCase(org.jooq.conf.RenderNameCase.AS_IS));
        config.set(new org.springframework.boot.jooq.autoconfigure.SpringTransactionProvider(manager));
        org.slf4j.LoggerFactory.getLogger(DataSourceConfiguration.class).info("JOOQ_TRANSACTION_PROVIDER={}", config.transactionProvider().getClass().getName());
        return DSL.using(config);
    }
}
