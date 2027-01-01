package com.example.platform.ingest.preflight.persistence.read;

import com.example.platform.ingest.preflight.persistence.SafePreflightReportRecordRepository;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class SafePreflightReportReadService {

    private final SafePreflightReportRecordRepository repository;
    private final SafePreflightReportReadMapper mapper;

    public SafePreflightReportReadService(SafePreflightReportRecordRepository repository,
                                           SafePreflightReportReadMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    public SafePreflightReportRecordListResponse listRecords(String tenantId, String projectId,
                                                              String rawMediaProductId, int limit, int offset) {
        var records = repository.findVisible(tenantId, projectId, rawMediaProductId);
        var items = records.stream()
            .skip(offset)
            .limit(limit)
            .map(mapper::toListItem)
            .toList();

        return new SafePreflightReportRecordListResponse(tenantId, projectId, items, records.size(), limit, offset);
    }

    public Optional<SafePreflightReportRecordDetailResponse> getRecord(String tenantId, String projectId, Long recordId) {
        return repository.findByIdAndTenantProject(recordId, tenantId, projectId).map(mapper::toDetailResponse);
    }
}
