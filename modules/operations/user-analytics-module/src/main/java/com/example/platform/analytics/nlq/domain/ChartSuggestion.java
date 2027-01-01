package com.example.platform.analytics.nlq.domain;

public record ChartSuggestion(
    String chartType,
    String xField,
    String yField,
    String groupField,
    String title,
    String reason
) {}
