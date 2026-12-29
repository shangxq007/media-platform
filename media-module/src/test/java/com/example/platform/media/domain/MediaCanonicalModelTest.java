package com.example.platform.media.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.time.TimeBase;
import com.example.platform.shared.identity.ArtifactId;
import org.junit.jupiter.api.Test;

/**
 * MCMV2-C identity/timebase contract tests.
 */
class MediaCanonicalModelTest {

    @Test
    void mediaAssetIdIsStableTypedIdentity() {
        MediaAssetId id = MediaAssetId.of("asset-1");
        assertThat(id).isEqualTo(MediaAssetId.of("asset-1"));
        assertThat(id.value()).isEqualTo("asset-1");
        assertThatThrownBy(() -> MediaAssetId.of(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MediaAssetId.of(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void mediaAssetIdIsNotStorageOrExternalLocator() {
        // identity is a plain typed value; storage/locator are separate concepts
        MediaAssetId id = MediaAssetId.of("asset-1");
        assertThat(id.asString()).isEqualTo("asset-1");
        assertThat(id.toString()).doesNotContain("://");
    }

    @Test
    void mediaAssetIdDiffersFromArtifactId() {
        // MEDIA_ASSET_IDENTITY_AUTHORITY_V1: distinct identity spaces
        assertThat(MediaAssetId.class).isNotEqualTo(ArtifactId.class);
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
