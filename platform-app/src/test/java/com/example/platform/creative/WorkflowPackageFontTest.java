package com.example.platform.creative;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkflowPackageFontTest {
    @Test void missingDamagedOrIncompatibleFontCannotBind() {
        assertThrows(IllegalArgumentException.class, () -> WorkflowPackages.font(null,null));
        assertThrows(IllegalArgumentException.class, () -> WorkflowPackages.font("YWJj","wrong"));
        assertThrows(IllegalArgumentException.class, () -> WorkflowPackages.font("YWJj",
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
    }

}
