package com.example.platform.creative;

import com.example.platform.creative.BriefWorkflow.*;
import com.example.platform.creative.ProjectCreativeVersions.Family;

final class BriefRecords {
    private BriefRecords() {}
    static final Family<BriefTemplate> BRIEF_TEMPLATE = new Family<>("BRIEF_TEMPLATE", BriefTemplate.class);
    static final Family<BriefRun> BRIEF_RUN = new Family<>("BRIEF_RUN", BriefRun.class);
    static final Family<Decision> BRIEF_DECISION = new Family<>("BRIEF_DECISION", Decision.class, true);
    static final Family<Choice> BRIEF_REVIEW = new Family<>("BRIEF_REVIEW", Choice.class);
    record Operation(String digest) {}
    static final Family<Operation> BRIEF_RECEIPT = new Family<>("BRIEF_RECEIPT", Operation.class);
}
