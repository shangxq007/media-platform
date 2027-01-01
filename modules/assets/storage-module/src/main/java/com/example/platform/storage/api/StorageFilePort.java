package com.example.platform.storage.api;
import com.example.platform.storage.contract.StorageReference;
/** Owner boundary for uploaded-media reference registration. */
public interface StorageFilePort {
    StorageReference registerUpload(StorageOwnershipScope scope, String storageUri, String expectedKey, String contentType);
}
