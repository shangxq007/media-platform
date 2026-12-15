package com.example.platform.workflow;

import org.springframework.context.annotation.Import;

/** Worker-only installation of shot and creative result activities. */
@Import(com.example.platform.workflow.run.ShotActivities.class)
public class ShotWorkerConfiguration {}
