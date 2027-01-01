package com.example.platform.analytics.nlq.app;

import com.example.platform.analytics.nlq.domain.QueryResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class QueryExecutionService {

    private static final Logger log = LoggerFactory.getLogger(QueryExecutionService.class);

    private final NamedParameterJdbcTemplate queries;
    private final TransactionTemplate readOnly;
    private final ResultRedactionService resultRedactionService;
    private final ResultSummarizer resultSummarizer;
    private final ChartSuggestionService chartSuggestionService;

    public QueryExecutionService(DataSource dataSource, ResultRedactionService resultRedactionService,
            ResultSummarizer resultSummarizer, ChartSuggestionService chartSuggestionService) {
        this.queries = new NamedParameterJdbcTemplate(dataSource);
        var transactions = new DataSourceTransactionManager(dataSource);
        transactions.setEnforceReadOnly(true);
        this.readOnly = new TransactionTemplate(transactions);
        readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readOnly.setReadOnly(true);
        this.resultRedactionService = resultRedactionService;
        this.resultSummarizer = resultSummarizer;
        this.chartSuggestionService = chartSuggestionService;
    }

    public QueryResult execute(String sql, Map<String, Object> parameters, int maxRows, int timeoutSeconds) {
        String queryId = "qry_" + java.util.UUID.randomUUID().toString().replace("-", "");
        long start = System.nanoTime();
        List<String> columns = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            if (maxRows <= 0 || maxRows > SqlCostEstimator.DEFAULT_MAX_ROWS || timeoutSeconds <= 0) {
                throw new IllegalArgumentException("Invalid query limits");
            }
            // Limits belong to this statement. Never mutate a shared template or keep a
            // database transaction open while preparing summaries.
            readOnly.executeWithoutResult(tx -> queries.execute(sql, parameters, statement -> {
                statement.setMaxRows(maxRows);
                statement.setQueryTimeout(timeoutSeconds);
                try (var rs = statement.executeQuery()) {
                    var metadata = rs.getMetaData();
                    for (int i = 1; i <= metadata.getColumnCount(); i++) {
                        columns.add(metadata.getColumnLabel(i));
                    }
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 0; i < columns.size(); i++) row.put(columns.get(i), rs.getObject(i + 1));
                        rows.add(row);
                    }
                }
                return null;
            }));
            resultRedactionService.redact(rows);
        } catch (RuntimeException failure) {
            log.warn("Query {} failed ({})", queryId, failure.getClass().getSimpleName());
            return new QueryResult(queryId, List.of(), List.of(), 0, false,
                    (System.nanoTime() - start) / 1_000_000, null, List.of(), List.of("Query execution failed"), false);
        }

        boolean truncated = rows.size() >= maxRows;
        List<String> warnings = truncated ? List.of("Results were limited to " + maxRows + " rows") : List.of();
        return new QueryResult(queryId, columns, rows, rows.size(), truncated,
                (System.nanoTime() - start) / 1_000_000, resultSummarizer.summarize(columns, rows),
                chartSuggestionService.suggest(columns, rows), warnings, true);
    }
}
