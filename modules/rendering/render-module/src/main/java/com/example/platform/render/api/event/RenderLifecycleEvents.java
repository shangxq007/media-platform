package com.example.platform.render.api.event;

/** Append only the four typed Render lifecycle facts to the transaction's outbox. */
public interface RenderLifecycleEvents {
    void publishEvent(RenderJobCreatedEvent event);
    void publishEvent(RenderJobStatusChangedEvent event);
    void publishEvent(RenderJobCompletedEvent event);
    void publishEvent(RenderJobFailedEvent event);
}
