package com.example.platform.composition;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.composition.app.RegistryAvailabilityProjection;
import com.example.platform.composition.domain.CompositionModels.Availability;
import com.example.platform.composition.domain.CompositionModels.ExecutionMode;
import com.example.platform.extension.api.port.CapabilityRegistryPort;
import com.example.platform.extension.api.port.PluginRegistries;
import com.example.platform.extension.api.port.PluginRegistrationPort;
import com.example.platform.extension.domain.CapabilityDescriptor;
import com.example.platform.extension.domain.HandledObjectDescriptor;
import com.example.platform.extension.domain.InvocationContract;
import com.example.platform.extension.domain.PermissionDescriptor;
import com.example.platform.extension.domain.PluginDescriptor;
import com.example.platform.extension.domain.PluginGuarantee;
import com.example.platform.extension.domain.PluginRuntimeRequirement;
import com.example.platform.extension.domain.ResourceRequirement;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * COVER-PROVIDER-PLATFORM-REGISTER-001 + COVER-THUMBNAIL-REBUILD-001 (action 1):
 * {@code media.cover-image} and {@code media.thumbnail} are part of the composition capability
 * catalog, declared on the platform Artifact contract (subject Artifact in, produced Artifact out).
 * The entries are declared by the platform, not derived from a provider being loaded, so they are
 * listed even when no provider implementation is registered.
 *
 * <p>Availability is derived from the registered, healthy implementation whose declared contract
 * matches the catalog: with no matching implementation the capability is UNAVAILABLE and does not
 * resolve to a provider binding (fail-closed), and a registered contribution declaring the catalog
 * Artifact contract makes it AVAILABLE and resolvable.
 */
class CompositionCapabilityCatalogCoverImageTest {

    private static RegistryAvailabilityProjection catalog() {
        var registry = PluginRegistries.standalone();
        return new RegistryAvailabilityProjection(com.example.platform.extension.api.port.PluginRegistries.lookup((CapabilityRegistryPort) registry, registry));
    }

    /** Registry-backed projection plus the registry it was built over (for provider registration). */
    record Composition(PluginRegistrationPort registry, RegistryAvailabilityProjection projection) {}

    static Composition composition() {
        PluginRegistrationPort registry = PluginRegistries.standalone();
        return new Composition(registry,
                new RegistryAvailabilityProjection(com.example.platform.extension.api.port.PluginRegistries.lookup((CapabilityRegistryPort) registry, registry)));
    }

    /** A provider contribution declaring one capability with the given reference-type names. */
    static PluginRegistrationPort.Registration registerProvider(
            PluginRegistrationPort registry,
            String pluginId,
            String capabilityId,
            String inputReferenceType,
            String outputReferenceType) {
        return registerContribution(
                registry, pluginId, inputReferenceType, outputReferenceType, List.of(capabilityId));
    }

    /** A provider contribution declaring a capability list with the given reference-type names. */
    private static PluginRegistrationPort.Registration registerContribution(
            PluginRegistrationPort registry,
            String pluginId,
            String inputReferenceType,
            String outputReferenceType,
            List<String> capabilityIds) {
        return registry.registerRuntime(new PluginDescriptor(
                pluginId,
                "1.0.0",
                "1",
                "test-vendor",
                capabilityIds.stream()
                        .map(capabilityId -> new CapabilityDescriptor(
                                capabilityId, "1.0", "test", inputReferenceType, outputReferenceType,
                                CapabilityDescriptor.InvocationMode.SYNC_ONLY))
                        .toList(),
                List.of(new HandledObjectDescriptor(
                        "ExecutableTask", "1",
                        "com.example.platform.execution.taskgraph.ExecutableTask",
                        List.of("providerBindingPin"), List.of(),
                        HandledObjectDescriptor.TenantBehavior.TENANT_SCOPED)),
                InvocationContract.syncOnlyDefault(),
                List.of(new PermissionDescriptor("ffmpeg.execute")),
                new ResourceRequirement(
                        1, 256, 50, 0, 64L * 1024 * 1024, 64L * 1024 * 1024, 60_000L, false, 4096, false, 60_000L),
                PluginRuntimeRequirement.trustedInProcess(),
                PluginGuarantee.noneDeclared()));
    }

    private static Availability availabilityOf(RegistryAvailabilityProjection projection, String capabilityId) {
        return projection.publicAvailability().stream()
                .filter(capability -> capability.capabilityId().equals(capabilityId))
                .findFirst().orElseThrow().availability();
    }

    @Test
    void catalogDeclaresMediaCoverImageOnThePlatformArtifactContract() {
        var entry = catalog().publicAvailability().stream()
                .filter(capability -> capability.capabilityId().equals("media.cover-image"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "media.cover-image missing from the composition capability catalog"));

        assertThat(entry.version()).isEqualTo("1.0");
        assertThat(entry.input().name()).isEqualTo("Artifact");
        assertThat(entry.output().name()).isEqualTo("Artifact");
        assertThat(entry.executionModes()).contains(ExecutionMode.ASYNCHRONOUS);
        assertThat(entry.assetTypes()).contains("image");
        assertThat(entry.mediaTypes()).contains("video/mp4");
        assertThat(entry.reliability().cancellable()).isTrue();
        assertThat(entry.reliability().retryable()).isTrue();
        // No provider implementation is registered in this catalog composition, so availability is
        // fail-closed UNAVAILABLE.
        assertThat(entry.availability()).isEqualTo(Availability.UNAVAILABLE);
    }

    @Test
    void catalogStillContainsThePreExistingCapabilities() {
        var ids = catalog().publicAvailability().stream()
                .map(capability -> capability.capabilityId())
                .toList();
        assertThat(ids).contains("media.transcode", "media.thumbnail", "media.cover-image");
    }

    @Test
    void catalogResolvesCoverImageByCapabilityAndVersionRange() {
        var projection = catalog();
        assertThat(projection.resolve("media.cover-image", "1.0")).isPresent();
        assertThat(projection.resolve("media.cover-image", ">=1.0")).isPresent();
        assertThat(projection.resolve("media.cover-image", "2.0")).isEmpty();
    }

    /**
     * Fail-closed control: a healthy candidate whose declared contract does NOT match the catalog
     * entry keeps the capability UNAVAILABLE, and an UNAVAILABLE capability never resolves to a
     * provider binding.
     */
    @Test
    void unavailableCapabilityDoesNotResolveToAProviderBinding() {
        var underTest = composition();
        registerProvider(underTest.registry(), "media.ffmpeg.frameextract", "media.cover-image",
                "ExecutableTask", "ProviderExecutionOutput");

        assertThat(availabilityOf(underTest.projection(), "media.cover-image"))
                .isEqualTo(Availability.UNAVAILABLE);
        assertThat(underTest.registry().findCapabilityCandidates("media.cover-image", "1.0"))
                .as("a healthy candidate exists, so only the availability gate can make this empty")
                .hasSize(1);
        assertThat(underTest.projection().resolveProviderBound("media.cover-image", "1.0")).isEmpty();
    }

    /**
     * A registered contribution that declares the catalog's Artifact capability contract makes
     * {@code media.cover-image} AVAILABLE and resolvable. This is the corrected catalog semantics
     * for the cover capability (COVER-THUMBNAIL-REBUILD-001, action 1), consistent with the
     * thumbnail control below; availability is derived from a real registration, not pinned.
     */
    @Test
    void registeredContributionDeclaringTheCatalogContractMakesCoverImageAvailable() {
        var underTest = composition();
        registerProvider(underTest.registry(), "media.ffmpeg.frameextract", "media.cover-image",
                "Artifact", "Artifact");

        assertThat(availabilityOf(underTest.projection(), "media.cover-image"))
                .isEqualTo(Availability.AVAILABLE);
        assertThat(underTest.projection().resolveProviderBound("media.cover-image", "1.0"))
                .isPresent()
                .get()
                .extracting(binding -> binding.providerRegistryReference())
                .isEqualTo("media.ffmpeg.frameextract@1.0.0");
    }

    /**
     * Fail-closed control for cover: with no healthy implementation registered, the capability is
     * UNAVAILABLE and resolution is empty (the pending pin is gone, but the guard is not weakened).
     */
    @Test
    void coverImageWithoutAHealthyImplementationStaysUnavailableAndDoesNotResolve() {
        var projection = catalog();

        assertThat(availabilityOf(projection, "media.cover-image")).isEqualTo(Availability.UNAVAILABLE);
        assertThat(projection.resolveProviderBound("media.cover-image", "1.0")).isEmpty();
    }

    /**
     * Control: the availability gate must not blanket-empty resolution. A capability the catalog
     * reports AVAILABLE (a healthy provider whose declared types match the catalog contract) still
     * resolves to a provider binding exactly as before.
     */
    @Test
    void availableCapabilityStillResolvesToAProviderBinding() {
        var underTest = composition();
        registerProvider(underTest.registry(), "media.ffmpeg.frameextract", "media.thumbnail",
                "Artifact", "Artifact");

        assertThat(availabilityOf(underTest.projection(), "media.thumbnail"))
                .isEqualTo(Availability.AVAILABLE);
        assertThat(underTest.projection().resolveProviderBound("media.thumbnail", "1.0"))
                .isPresent()
                .get()
                .extracting(binding -> binding.providerRegistryReference())
                .isEqualTo("media.ffmpeg.frameextract@1.0.0");
    }

    /**
     * COVER-THUMBNAIL-UNIFY-001: the single capability-neutral frame-extract contribution declares
     * both frame-extract capabilities on the catalog Artifact contract, so {@code media.cover-image}
     * and {@code media.thumbnail} are both reported AVAILABLE from one registration.
     */
    @Test
    void oneMultiCapabilityContributionMakesCoverAndThumbnailAvailable() {
        var underTest = composition();
        registerContribution(underTest.registry(), "media.ffmpeg.frameextract", "Artifact", "Artifact",
                List.of("media.cover-image", "media.thumbnail"));

        assertThat(availabilityOf(underTest.projection(), "media.cover-image"))
                .isEqualTo(Availability.AVAILABLE);
        assertThat(availabilityOf(underTest.projection(), "media.thumbnail"))
                .isEqualTo(Availability.AVAILABLE);
    }

    @Test
    void bindingUsesTheExactCompatibleRegistrationEvenWhenAnotherPluginSortsFirst() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.alpha", "media.thumbnail", "Artifact", "ProviderExecutionOutput");
        registerProvider(fixture.registry(), "media.beta", "media.thumbnail", "Artifact", "Artifact");
        assertOnlyCompatibleBinding(fixture, "media.beta");
    }

    @Test
    void firstCompatibleBindingSurvivesReverseRegistrationAndAnotherHealthyCandidate() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.beta", "media.thumbnail", "Artifact", "ProviderExecutionOutput");
        registerProvider(fixture.registry(), "media.alpha", "media.thumbnail", "Artifact", "Artifact");
        assertOnlyCompatibleBinding(fixture, "media.alpha");
    }

    @Test
    void registeringTheCompatibleContributionBeforeTheIncompatibleOneKeepsTheSamePin() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.beta", "media.thumbnail", "Artifact", "Artifact");
        registerProvider(fixture.registry(), "media.alpha", "media.thumbnail", "Artifact", "ProviderExecutionOutput");
        assertOnlyCompatibleBinding(fixture, "media.beta");
    }

    private static void assertOnlyCompatibleBinding(Composition fixture, String compatible) {
        var registry = (CapabilityRegistryPort) fixture.registry();
        var implementations = registry.findImplementationsForContractVersion(
                com.example.platform.shared.identity.CapabilityId.of("media.thumbnail"),
                com.example.platform.shared.identity.ContractVersion.parse("1.0"));
        assertThat(implementations).extracting(i -> i.pluginId()).containsExactly("media.alpha", "media.beta");
        for (var implementation : implementations) {
            assertThat(fixture.registry().healthOf(implementation.pluginId()).eligible()).isTrue();
        }
        assertThat(availabilityOf(fixture.projection(), "media.thumbnail")).isEqualTo(Availability.AVAILABLE);
        var publicEntry = fixture.projection().resolve("media.thumbnail", "1.0").orElseThrow();
        assertThat(publicEntry.availability()).isEqualTo(Availability.AVAILABLE);
        assertThat(publicEntry.summary()).doesNotContain("media.alpha", "media.beta");
        assertThat(fixture.projection().resolveProviderBound("media.thumbnail", "1.0").orElseThrow()
                .providerRegistryReference()).isEqualTo(compatible + "@1.0.0");
        assertThat(fixture.projection().resolveProviderBound("media.thumbnail", "2.0")).isEmpty();
    }

    @Test
    void unhealthyCompatibleAndHealthyIncompatibleCannotCombineTheirQualifications() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.alpha", "media.cover-image", "ExecutableTask", "Artifact");
        registerProvider(fixture.registry(), "media.beta", "media.cover-image", "Artifact", "Artifact");
        var plugins = org.mockito.Mockito.spy(fixture.registry());
        org.mockito.Mockito.doReturn(new com.example.platform.extension.domain.PluginHealth(
                "media.beta", com.example.platform.extension.domain.PluginHealth.State.UNHEALTHY))
                .when(plugins).healthOf("media.beta");
        var projection = new RegistryAvailabilityProjection(com.example.platform.extension.api.port.PluginRegistries.lookup((CapabilityRegistryPort) fixture.registry(), plugins));
        assertThat(availabilityOf(projection, "media.cover-image")).isEqualTo(Availability.UNAVAILABLE);
        assertThat(projection.resolveProviderBound("media.cover-image", "1.0")).isEmpty();
    }

    @Test
    void aManifestAloneCannotSupplyTheMissingTranscodeAdapter() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.alpha", "media.transcode", "Artifact", "Artifact");
        assertThat(availabilityOf(fixture.projection(), "media.transcode")).isEqualTo(Availability.UNAVAILABLE);
        assertThat(fixture.projection().resolveProviderBound("media.transcode", "1.0")).isEmpty();
    }

    @Test
    void sameIdentifierWithInconsistentImplementationVersionIsUnavailable() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.same", "media.thumbnail", "Artifact", "Artifact");
        var stale = org.mockito.Mockito.spy((CapabilityRegistryPort) fixture.registry());
        var id = com.example.platform.shared.identity.CapabilityId.of("media.thumbnail");
        var version = com.example.platform.shared.identity.ContractVersion.of(1, 0);
        var actual = stale.findImplementationsForContractVersion(id, version).getFirst();
        var older = com.example.platform.extension.domain.CapabilityImplementation.of(
                actual.implementationId(), actual.pluginId(), id, version, "0.9.0");
        org.mockito.Mockito.doReturn(java.util.List.of(older)).when(stale)
                .findImplementationsForContractVersion(id, version);
        org.mockito.Mockito.doReturn(java.util.Optional.of(older)).when(stale)
                .findImplementationById(actual.implementationId());
        var catalog = new RegistryAvailabilityProjection(PluginRegistries.lookup(stale, fixture.registry()));
        assertThat(availabilityOf(catalog, "media.thumbnail")).isEqualTo(Availability.UNAVAILABLE);
        assertThat(catalog.resolveProviderBound("media.thumbnail", "1.0")).isEmpty();
    }

    @Test
    void catalogDoesNotInventAPriceOrLeakABindingAndRejectsRetiredRegistration() {
        var fixture = composition();
        registerProvider(fixture.registry(), "media.same", "media.thumbnail", "Artifact", "Artifact");
        var entry = fixture.projection().resolve("media.thumbnail", "1.0").orElseThrow();
        assertThat(entry.estimate()).isNull();
        assertThat(entry.summary()).doesNotContain("media.same");
        var stale = org.mockito.Mockito.spy((CapabilityRegistryPort) fixture.registry());
        org.mockito.Mockito.doReturn(java.util.Optional.empty()).when(stale)
                .findImplementationById(org.mockito.ArgumentMatchers.any());
        var projection = new RegistryAvailabilityProjection(com.example.platform.extension.api.port.PluginRegistries.lookup(stale, fixture.registry()));
        assertThat(availabilityOf(projection, "media.thumbnail")).isEqualTo(Availability.UNAVAILABLE);
        assertThat(projection.resolveProviderBound("media.thumbnail", "1.0")).isEmpty();
    }
}
