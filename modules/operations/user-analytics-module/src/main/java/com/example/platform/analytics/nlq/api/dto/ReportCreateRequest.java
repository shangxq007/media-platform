package com.example.platform.analytics.nlq.api.dto;

import com.example.platform.analytics.nlq.domain.ReportSchedule;
import com.example.platform.analytics.nlq.domain.ReportWidget;

import java.util.List;

public record ReportCreateRequest(
    String tenantId,
    String workspaceId,
    String name,
    String description,
    List<ReportWidget> widgets,
    List<String> queryDefinitions,
    String createdBy,
    String visibility,
    ReportSchedule schedule
) {}
