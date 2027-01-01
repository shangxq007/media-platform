package com.example.platform.config.mediaexecution;

import com.example.platform.config.artifact.SourceMediaSandboxProbe;
import org.springframework.context.annotation.Import;

/** Isolated worker wiring for verification of committed representations. */
@Import({SourceRepresentationVerifier.class, SourceMediaSandboxProbe.class})
public class RepresentationVerification {}
