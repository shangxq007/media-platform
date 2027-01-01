package com.example.platform.workflow;

import org.springframework.context.annotation.Import;

/** Worker-only installation of shot, creative and ordinary process projections. */
@Import(com.example.platform.workflow.run.ShotActivities.class)
public class ShotWorkerConfiguration {}
