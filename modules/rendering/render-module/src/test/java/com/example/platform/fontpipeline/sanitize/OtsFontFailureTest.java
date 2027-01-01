package com.example.platform.fontpipeline.sanitize;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.fonttext.resource.FontContentDigest;
import com.example.platform.fonttext.security.FontSecurityState;
import com.example.platform.sandbox.BoundedCapture;
import com.example.platform.sandbox.SandboxExecutionResult;
import com.example.platform.sandbox.SandboxFailure;
import com.example.platform.sandbox.SandboxFailureCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sandbox observations are local fixtures. Real sanitization runs separately in OtsFontSanitizerTest. */
class OtsFontFailureTest {
    @TempDir Path directory;

    private static void check(Path output, OptionalInt exit, SandboxFailureCode failure,
            SanitizationOutcome expected) throws IOException {
        byte[] input = {1, 2};
        var request = new FontSanitizeRequest(input, FontContentDigest.ofBytes(input), "font/ttf");
        var empty = new BoundedCapture(new byte[0], false);
        var execution = new SandboxExecutionResult(exit, empty, empty,
                Optional.ofNullable(failure).map(code -> SandboxFailure.of(code, code.name(), Set.of())), null);
        var result = OtsFontSanitizer.classify(request, execution, output);
        assertEquals(expected, result.outcome());
        assertEquals(FontSecurityState.RAW, result.state());
        assertEquals(request.sourceDigest(), result.sourceDigest());
        assertNull(result.contentDigest());
        assertNull(result.sanitizedBytes());
    }

    @Test
    void failedLaunchOrMissingExitCannotReuseBytes() throws IOException {
        Path previous = Files.write(directory.resolve("previous"), new byte[] {1});
        check(previous, OptionalInt.empty(), SandboxFailureCode.PROCESS_LAUNCH_FAILED, SanitizationOutcome.UNAVAILABLE);
        check(previous, OptionalInt.empty(), null, SanitizationOutcome.UNAVAILABLE);
        check(previous, OptionalInt.of(0), SandboxFailureCode.SANDBOX_CLEANUP_FAILED, SanitizationOutcome.UNAVAILABLE);
        check(previous, OptionalInt.of(0), SandboxFailureCode.PROCESS_CRASHED, SanitizationOutcome.REJECTED);
    }

    @Test
    void zeroExitRequiresNonemptyRegularOutput() throws IOException {
        Path output = directory.resolve("new");
        check(output, OptionalInt.of(0), null, SanitizationOutcome.UNAVAILABLE);
        check(Files.createFile(output), OptionalInt.of(0), null, SanitizationOutcome.UNAVAILABLE);
        check(directory, OptionalInt.of(0), null, SanitizationOutcome.UNAVAILABLE);
        Path link = Files.createSymbolicLink(directory.resolve("alias"), Files.write(output, new byte[] {1}));
        check(link, OptionalInt.of(0), null, SanitizationOutcome.UNAVAILABLE);
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(output));
    }
}
