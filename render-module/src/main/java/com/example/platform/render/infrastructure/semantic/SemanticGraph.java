package com.example.platform.render.infrastructure.semantic;

/** Only fixed public descriptions and aggregate counts cross the read boundary. */
record SemanticGraph(Outcome outcome, String explanation, String decisionSummary, int stepCount) {
    enum Outcome {
        COMPLETED("Completed successfully", "success"),
        FAILED("Failed", "error"),
        REJECTED("Rejected", "warning"),
        IN_PROGRESS("In progress", "info"),
        CANCELLED("Cancelled", "warning");

        final String label;
        final String severity;

        Outcome(String label, String severity) {
            this.label = label;
            this.severity = severity;
        }
    }

    String toAiPrompt() {
        return "Render job analysis\n" + outcome.label + "\n" + explanation + "\n" + decisionSummary;
    }
}
