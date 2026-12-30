package com.example.platform.analytics.nlq.app;

import com.example.platform.analytics.nlq.domain.QueryHistoryRecord;
import com.example.platform.analytics.nlq.infrastructure.NlqJdbcRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

@Service
public class QueryHistoryService {

    private static final Logger log = LoggerFactory.getLogger(QueryHistoryService.class);

    private final NlqJdbcRepository jdbcRepository;

    public QueryHistoryService(NlqJdbcRepository jdbcRepository) {
        this.jdbcRepository = jdbcRepository;
    }

    public QueryHistoryRecord record(String userId, String tenantId, String workspaceId,
            String questionRedacted, String sql, List<String> datasets,
            int rowCount, long durationMs, String riskLevel, String status, String errorCode) {
        String queryId = ("qry_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        String sqlHash = hashSql(sql);

        QueryHistoryRecord record = new QueryHistoryRecord(
            queryId, userId, tenantId, workspaceId, questionRedacted, sqlHash,
            datasets != null ? datasets : List.of(), rowCount, durationMs, riskLevel,
            status, errorCode, Instant.now()
        );

        jdbcRepository.saveQueryHistory(record);
        log.info("QueryHistoryService: recorded queryId={}, userId={}, status={}", queryId, userId, status);
        return record;
    }

    private String hashSql(String sql) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(sql.getBytes());
            return Base64.getEncoder().encodeToString(hash).substring(0, 16);
        } catch (Exception e) {
            return "h_" + sql.hashCode();
        }
    }
}
