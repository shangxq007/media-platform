package com.example.platform.storage.api;

/** Bounded derived output without a caller-selected path. */
public interface DocumentStorage {
    StorageOutputPort.WrittenOutput writeHtml(StorageOwnershipScope owner, IssuanceIdempotencyKey key, byte[] html);
}
