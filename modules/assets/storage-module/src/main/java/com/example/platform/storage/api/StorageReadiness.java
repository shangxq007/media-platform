package com.example.platform.storage.api;

/** Existing deployment-admin facts only. Never return connection settings or secrets. */
public interface StorageReadiness {
    record Snapshot(boolean enabled, String compatibility, String defaultBucket) {}
    Snapshot deployment();
}
