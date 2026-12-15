package com.example.platform.workflow;

import java.util.List;

/** Authorized shot requests and their exact picture results, without the workflow input envelope. */
public interface ShotProduction {
    record ShotDelivery(String id, String status, String input, String output) {}
    CreativeRuns.View cancel(String tenant, String id);
    String startShotProduction(String tenant, String project, String key, String pinnedInputs);
    List<ShotDelivery> shotDeliveries(String tenant, String project, String runId);
}
