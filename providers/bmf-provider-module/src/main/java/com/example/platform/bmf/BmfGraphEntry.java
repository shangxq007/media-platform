package com.example.platform.bmf;

/** Versioned private process ABI. Each module accepts only its own validated positional schema. */
enum BmfGraphEntry {
    SINGLE("single"), CONCAT("concat"), MULTITRACK("multitrack"), REPRESENTATION("representation");

    private final String module;

    BmfGraphEntry(String name) {
        module = "gbmf_v1." + name;
    }

    String module() {
        return module;
    }
}
