package com.example.platform.analytics.nlq.api.dto;

import com.example.platform.analytics.nlq.domain.ReportSchedule;
import com.example.platform.analytics.nlq.domain.ReportWidget;

import java.util.List;

public record ReportUpdateRequest(
    String name,
    String description,
    List<ReportWidget> widgets,
    List<String> queryDefinitions,
    String visibility,
    ReportSchedule schedule
) {}
