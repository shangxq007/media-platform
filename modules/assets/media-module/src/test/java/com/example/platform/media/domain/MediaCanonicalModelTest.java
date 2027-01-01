package com.example.platform.media.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.media.domain.time.TimeBase;
import com.example.platform.shared.identity.ArtifactId;
import org.junit.jupiter.api.Test;

/**
 * MCMV2-C identity/timebase contract tests.
 */
class MediaCanonicalModelTest {

    @Test
    void artifactIdIsStableTypedIdentity() {
        ArtifactId id = new ArtifactId("asset-1");
        assertThat(id).isEqualTo(new ArtifactId("asset-1"));
        assertThat(id.value()).isEqualTo("asset-1");
        assertThatThrownBy(() -> new ArtifactId(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ArtifactId(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void artifactIdIsNotStorageOrExternalLocator() {
        // identity is a plain typed value; storage/locator are separate concepts
        ArtifactId id = new ArtifactId("asset-1");
        assertThat(id.value()).isEqualTo("asset-1");
        assertThat(id.toString()).doesNotContain("://");
    }

    @Test
    void mediaStreamIdDiffersFromArtifactId() {
        // A stream is selected within an immutable Artifact.
        assertThat(MediaStreamId.class).isNotEqualTo(ArtifactId.class);
    }

    @Test
    void timeBaseIsExactRationalAndReduced() {
        TimeBase tb = TimeBase.of(2, 4);
        assertThat(tb.numerator()).isEqualTo(1);
        assertThat(tb.denominator()).isEqualTo(2);
        assertThatThrownBy(() -> TimeBase.of(1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TimeBase.of(-1, 2)).isInstanceOf(IllegalArgumentException.class);
    }
}
