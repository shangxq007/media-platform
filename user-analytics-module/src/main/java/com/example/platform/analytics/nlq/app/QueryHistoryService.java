package com.example.platform.analytics.nlq.app;

import com.example.platform.analytics.nlq.domain.QueryHistoryRecord;
import com.example.platform.analytics.nlq.domain.QueryResult;
import com.example.platform.analytics.nlq.infrastructure.NlqJdbcRepository;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

@Service
public class QueryHistoryService {

    private final NlqJdbcRepository jdbcRepository;

    public QueryHistoryService(NlqJdbcRepository jdbcRepository) {
        this.jdbcRepository = jdbcRepository;
    }

    public QueryHistoryRecord record(QueryResult result, String userId, String tenantId, String workspaceId,
            String sql, List<String> datasets, String riskLevel) {
        var record = new QueryHistoryRecord(result.queryId(), userId, tenantId, workspaceId, null, hashSql(sql),
                datasets == null ? List.of() : datasets, result.rowCount(), result.durationMs(), riskLevel,
                result.successful() ? "SUCCESS" : "FAILED", result.successful() ? null : "NLQ_EXECUTION_FAILED",
                Instant.now());
        jdbcRepository.saveQueryHistory(record);
        return record;
    }

    private String hashSql(String sql) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash).substring(0, 16);
        } catch (Exception e) {
            return "h_" + sql.hashCode();
        }
    }
}
