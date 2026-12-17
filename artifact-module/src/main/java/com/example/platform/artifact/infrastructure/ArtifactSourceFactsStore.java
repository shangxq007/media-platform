package com.example.platform.artifact.infrastructure;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.app.ArtifactSourceCatalog;
import com.example.platform.artifact.contract.ArtifactScope;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.web.TenantGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Optional;
import java.util.List;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

/** Source structure is written once alongside the Artifact commit and read only by exact pin. */
@Repository
public class ArtifactSourceFactsStore implements ArtifactSourceFactsQuery, ArtifactSourceCatalog,
        com.example.platform.artifact.app.ArtifactRepresentationEvidence {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DSLContext dsl;
    private final com.example.platform.artifact.app.ArtifactContentRead content;
    private final com.example.platform.artifact.contract.ArtifactSourceProbePort probe;

    public ArtifactSourceFactsStore(DSLContext dsl, com.example.platform.artifact.app.ArtifactContentRead content,
            org.springframework.beans.factory.ObjectProvider<com.example.platform.artifact.contract.ArtifactSourceProbePort> probe) {
        this.dsl = dsl;
        this.content = content;
        this.probe = probe.getIfAvailable();
    }

    public void record(ArtifactScope scope, ArtifactId id, ContentDigest digest, ArtifactSourceFacts facts) {
        TenantGuard.assertSameTenant(scope.tenantId());
        String value = encode(facts, true, true, true, true, true, true, true);
        int changed = dsl.execute("""
                update artifacts.artifact set audit_provenance=jsonb_set(audit_provenance,'{sourceProbeV1}',
                    coalesce(audit_provenance->'sourceProbeV1',cast(? as jsonb)),true)
                where tenant_id=? and project_id=? and workspace_id=? and id=? and content_digest=?
                  and (audit_provenance->'sourceProbeV1' is null or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb)
                       or audit_provenance->'sourceProbeV1'=cast(? as jsonb))
                """, value, scope.tenantId(), scope.projectId(), scope.workspaceId(), id.value(),
                digest.canonicalValue(), value, encode(facts, true, true, true, true, true, true), encode(facts, true, true, true, true, true), encode(facts, false, false, false, false, false),
                encode(facts, true, false, false, false, false), encode(facts, true, true, false, false, false),
                encode(facts, true, true, true, false, false), encode(facts, true, true, true, true, false));
        if (changed != 1) throw new IllegalStateException("source facts conflict or scoped Artifact unavailable");
    }

    @Override
    public void recordProof(com.example.platform.artifact.app.ArtifactProjectScope scope,ArtifactId output,ContentDigest digest,Proof proof) {
        TenantGuard.assertSameTenant(scope.tenantId());
        var encoded=JSON.valueToTree(proof).toString();
        int changed=dsl.execute("""
                update artifacts.artifact set audit_provenance=jsonb_set(coalesce(audit_provenance,'{}'::jsonb),
                    '{representationProofV1}',cast(? as jsonb),true)
                where tenant_id=? and project_id=? and id=? and content_digest=? and artifact_kind='DERIVED_MEDIA'
                  and (audit_provenance->'representationProofV1' is null or audit_provenance->'representationProofV1'=cast(? as jsonb))
                """,encoded,scope.tenantId(),scope.projectId(),output.value(),digest.canonicalValue(),encoded);
        if(changed!=1)throw new IllegalStateException("Conflicting representation proof or unavailable output");
    }
    @Override
    public Optional<Proof> proof(com.example.platform.artifact.app.ArtifactProjectScope scope,ArtifactId output,ContentDigest digest) {
        TenantGuard.assertSameTenant(scope.tenantId());
        return dsl.fetchOptional("""
                select (audit_provenance->'representationProofV1')::text from artifacts.artifact
                where tenant_id=? and project_id=? and id=? and content_digest=? and state='AVAILABLE'
                """,scope.tenantId(),scope.projectId(),output.value(),digest.canonicalValue()).map(row->{
            String value=row.get(0,String.class);
            try {return value==null ? null : JSON.readValue(value,Proof.class);}
            catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Invalid representation proof",invalid);}
        });
    }

    @Override
    public Optional<ArtifactSourceFacts> find(String tenant, String project, ArtifactId id, ContentDigest digest) {
        TenantGuard.assertSameTenant(tenant);
        var row = dsl.fetchOne("""
                select (audit_provenance->'sourceProbeV1')::text from artifacts.artifact
                where tenant_id=? and project_id=? and id=? and content_digest=? and state='AVAILABLE'
                """, tenant, project, id.value(), digest.canonicalValue());
        if (row == null || row.get(0) == null) return Optional.empty();
        return Optional.of(decode(row.get(0, String.class)));
    }

    @Override
    public void requireOriginal(String tenant,String project,ArtifactId id,ContentDigest digest) {
        var original=content.readProjectSourceArtifact(new com.example.platform.artifact.app.ArtifactProjectScope(tenant,project),id);
        if (!digest.matches(original.digest())) throw new IllegalArgumentException("Required original digest differs");
    }
    @Override
    public Optional<ArtifactSourceFacts> findForExecution(String tenant, String project, ArtifactId id, ContentDigest digest) {
        return verified(tenant, project, id, digest, PlaybackFacts.EXECUTION);
    }

    @Override
    public Optional<ArtifactSourceFacts> findForAudioPlayback(String tenant, String project, ArtifactId id, ContentDigest digest) {
        return verified(tenant, project, id, digest, PlaybackFacts.ROUTED);
    }

    @Override
    public Optional<ArtifactSourceFacts> findForVideoPlayback(String tenant, String project, ArtifactId id, ContentDigest digest) {
        return verified(tenant, project, id, digest, PlaybackFacts.PICTURE);
    }

    @Override
    public Optional<ArtifactSourceFacts> findForPictureExecution(String tenant, String project, ArtifactId id, ContentDigest digest) {
        return verified(tenant, project, id, digest, PlaybackFacts.RASTER);
    }

    @Override
    public Optional<ArtifactSourceFacts> findForSpatialEditing(String tenant, String project, ArtifactId id, ContentDigest digest) {
        return verified(tenant, project, id, digest, PlaybackFacts.SPATIAL);
    }

    @Override
    public Optional<ArtifactSourceFacts> findForRepresentation(String tenant,String project,ArtifactId id,ContentDigest digest) {
        return verified(tenant,project,id,digest,PlaybackFacts.REPRESENTATION);
    }

    private enum PlaybackFacts { EXECUTION, PICTURE, ROUTED, RASTER, SPATIAL, REPRESENTATION }


    // Older immutable observations may lack a stream count or decoded coverage.
    // Reinspect the exact pinned bytes for this request, without rewriting the observation.
    private Optional<ArtifactSourceFacts> verified(String tenant, String project, ArtifactId id,
            ContentDigest digest, PlaybackFacts use) {
        var existing = find(tenant, project, id, digest);
        if (existing.isEmpty()) return existing;
        var saved = existing.get();
        // No decode can change a known incompatible stream layout.
        boolean playback = use == PlaybackFacts.PICTURE || use == PlaybackFacts.ROUTED;
        boolean needsRaster = (use == PlaybackFacts.RASTER || use == PlaybackFacts.SPATIAL) && saved.counts() != null && saved.counts().video() == 1
                && saved.streams().stream().anyMatch(stream -> stream.kind() == ArtifactSourceFacts.Kind.VIDEO
                        && !stream.stillImage() && (stream.nativePictureRaster() == null || use == PlaybackFacts.SPATIAL
                            && stream.nativePictureRaster().uprightSquarePixels() == null));
        boolean needsTiming = playback && saved.counts() != null
                && saved.counts().video() == 1 && (use != PlaybackFacts.ROUTED || saved.counts().audio() == 1)
                && saved.streams().stream().anyMatch(stream -> !stream.stillImage() && stream.decodedCoverage() == null
                        && (stream.kind() == ArtifactSourceFacts.Kind.VIDEO || use == PlaybackFacts.ROUTED));
        boolean needsObservation = use == PlaybackFacts.REPRESENTATION && saved.streams().stream()
                .anyMatch(stream -> !stream.stillImage() && stream.evidence() == null);
        if (saved.counts() != null && !needsTiming && !needsRaster && !needsObservation) return existing;
        if (probe == null) throw new IllegalArgumentException("Source stream verification unavailable");
        var source = content.readProjectSourceArtifact(new com.example.platform.artifact.app.ArtifactProjectScope(tenant, project), id);
        if (!source.digest().equals(digest)) throw new IllegalArgumentException("Source digest changed");
        try {
            var file = java.nio.file.Files.createTempFile("source-streams-", ".media");
            try {
                java.nio.file.Files.write(file, source.bytes());
                var observed = probe.probe(id, file, source.contentType());
                var counts = observed.counts();
                if (counts == null) throw new IllegalArgumentException("Source stream counts unavailable");
                if (saved.counts() != null && !saved.counts().equals(counts)) {
                    throw new IllegalArgumentException("Historical source stream count cannot be verified");
                }
                var verifiedStreams = new ArrayList<ArtifactSourceFacts.Stream>();
                for (var stream : saved.streams()) {
                    var actual = observed.streams().stream().filter(candidate -> candidate.kind() == stream.kind()
                            && candidate.streamId().equals(stream.streamId())).findFirst().orElseThrow(
                                    () -> new IllegalArgumentException("Historical source stream identity cannot be verified"));
                    var interval = stream.playbackInterval();
                    if (playback && interval == null) {
                        interval = actual.playbackInterval();
                    }
                    var coverage = stream.decodedCoverage();
                    if (playback && coverage == null) coverage = actual.decodedCoverage();
                    verifiedStreams.add(new ArtifactSourceFacts.Stream(stream.streamId(), stream.kind(), stream.duration(),
                            stream.displayAspectRatio(), stream.stillImage(), interval, coverage, actual.nativeSampleRate(),
                            actual.nativePictureRaster(),actual.evidence()));
                }
                return Optional.of(new ArtifactSourceFacts(saved.duration(), verifiedStreams, counts));
            } finally {
                java.nio.file.Files.deleteIfExists(file);
            }
        } catch (java.io.IOException unavailable) {
            throw new IllegalStateException("Source stream verification unavailable", unavailable);
        }
    }

    @Override
    public void recordUpload(String tenant, String project, ArtifactId id, ContentDigest digest, String name, ShotRendition rendition, SourcePredecessor previous) {
        TenantGuard.assertSameTenant(tenant);
        if (name == null || name.isBlank() || name.length() > 256 || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("bounded source display name required");
        }
        var metadata = JSON.createObjectNode().put("name", name);
        if (rendition != null) metadata.set("shotRendition", JSON.valueToTree(rendition));
        if (previous != null) {
            if (id.value().equals(previous.artifactId())) throw new IllegalArgumentException("A version cannot precede itself");
            metadata.set("previous", JSON.valueToTree(previous));
        }
        String value = metadata.toString();
        int changed = dsl.execute("""
                update artifacts.artifact set audit_provenance=jsonb_set(audit_provenance,'{sourceUploadV1}',
                    cast(? as jsonb),true)
                where tenant_id=? and project_id=? and id=? and content_digest=? and artifact_kind='SOURCE_MEDIA'
                  and (audit_provenance->'sourceUploadV1' is null
                       or audit_provenance->'sourceUploadV1'=cast(? as jsonb))
                """, value, tenant, project, id.value(), digest.canonicalValue(), value);
        if (changed != 1) throw new IllegalArgumentException("Source upload metadata differs from the registered artifact");
    }

    private static ShotRendition readRendition(String json) {
        if (json == null) return null;
        try { return JSON.readValue(json, ShotRendition.class); }
        catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid stored shot rendition", invalid);
        }
    }

    @Override
    public Optional<ShotRendition> shotRendition(String tenant, String project, ArtifactId id, ContentDigest digest) {
        TenantGuard.assertSameTenant(tenant);
        var row = dsl.fetchOne("""
                select (audit_provenance->'sourceUploadV1'->'shotRendition')::text from artifacts.artifact
                where tenant_id=? and project_id=? and id=? and content_digest=? and state='AVAILABLE'
                """, tenant, project, id.value(), digest.canonicalValue());
        return row == null ? Optional.empty() : Optional.ofNullable(readRendition(row.get(0, String.class)));
    }

    @Override
    public List<SourceEntry> list(String tenant, String project, int limit) {
        TenantGuard.assertSameTenant(tenant);
        return listSources(tenant, project, Math.max(1, Math.min(limit, 200)), null, null);
    }

    @Override
    public List<SourceEntry> renditions(String tenant, String project, ArtifactId current, String shotId) {
        TenantGuard.assertSameTenant(tenant);
        return listSources(tenant, project, 200, shotId, current.value());
    }

    private List<SourceEntry> listSources(String tenant, String project, int bounded, String shotId, String current) {
        return dsl.fetch("""
                select id,content_digest,byte_length,
                       coalesce(audit_provenance->'sourceUploadV1'->>'name',id) as display_name,
                       (audit_provenance->'sourceUploadV1'->'shotRendition')::text as shot,
                       audit_provenance #>> '{sourceUploadV1,previous,artifactId}' as prior_id,
                       audit_provenance #>> '{sourceUploadV1,previous,contentDigest}' as prior_digest,
                       (audit_provenance->'sourceProbeV1')::text as source_facts
                from artifacts.artifact where tenant_id=? and project_id=? and artifact_kind='SOURCE_MEDIA'
                  and state='AVAILABLE' and jsonb_exists(audit_provenance,'sourceProbeV1')
                and (cast(? as text) is null or coalesce(
                    audit_provenance #>> '{sourceUploadV1,shotRendition,intent,shotId}',
                    audit_provenance #>> '{sourceUploadV1,shotRendition,cameraSource,shotId}')=?)
                order by (id=?) desc,created_at desc,id asc limit ?
                """, tenant, project, shotId, shotId, current, bounded).map(row -> new SourceEntry(
                new ArtifactId(row.get("id", String.class)),
                ContentDigest.sha256(row.get("content_digest", String.class)),
                row.get("byte_length", Long.class), row.get("display_name", String.class),
                decode(row.get("source_facts", String.class)), readRendition(row.get("shot", String.class)),
                row.get("prior_id") == null ? null : new SourcePredecessor(row.get("prior_id", String.class), row.get("prior_digest", String.class))));
    }

    private static String encode(ArtifactSourceFacts facts, boolean includeDisplayAspect, boolean includeCounts,
            boolean includePlayback, boolean includeDecodedCoverage, boolean includeRaster) {
        return encode(facts, includeDisplayAspect, includeCounts, includePlayback, includeDecodedCoverage, includeRaster, false);
    }

    private static String encode(ArtifactSourceFacts facts, boolean includeDisplayAspect, boolean includeCounts,
            boolean includePlayback, boolean includeDecodedCoverage, boolean includeRaster, boolean includeSpatial) {
        return encode(facts, includeDisplayAspect, includeCounts, includePlayback, includeDecodedCoverage, includeRaster, includeSpatial, false);
    }

    private static String encode(ArtifactSourceFacts facts, boolean includeDisplayAspect, boolean includeCounts,
            boolean includePlayback, boolean includeDecodedCoverage, boolean includeRaster, boolean includeSpatial, boolean includeEvidence) {
        try {
            var root = JSON.createObjectNode();
            root.put("version", 1); root.put("durationTicks", facts.duration().ticks());
            root.put("durationScale", facts.duration().timeScale());
            if (includeCounts && facts.counts() != null) {
                var counts = root.putObject("streamCountsV1");
                counts.put("video", facts.counts().video());
                counts.put("audio", facts.counts().audio());
            }
            var streams = root.putArray("streams");
            facts.streams().stream().sorted(java.util.Comparator.comparing(ArtifactSourceFacts.Stream::streamId))
                    .forEach(stream -> { var node = streams.addObject(); node.put("id", stream.streamId());
                        node.put("kind", stream.kind().name()); node.put("durationTicks", stream.duration().ticks());
                        node.put("durationScale", stream.duration().timeScale());
                        if (stream.stillImage()) node.put("stillImageV1", true);
                        if (stream.nativeSampleRate() != null) node.put("nativeSampleRate", stream.nativeSampleRate());
                        if (includeEvidence && stream.evidence() != null)
                            node.set("streamEvidenceV2", JSON.valueToTree(stream.evidence()));
                        if (includeRaster && stream.nativePictureRaster() != null) {
                            var raster = node.putObject("nativePictureRasterV1");
                            raster.put("width", stream.nativePictureRaster().width());
                            raster.put("height", stream.nativePictureRaster().height());
                            if (includeSpatial && stream.nativePictureRaster().uprightSquarePixels() != null) {
                                raster.put("uprightSquarePixels", stream.nativePictureRaster().uprightSquarePixels());
                            }
                        }
                        if (includePlayback && stream.playbackInterval() != null) {
                            encodeInterval(node.putObject("playbackIntervalV1"), stream.playbackInterval());
                        }
                        if (includeDecodedCoverage && stream.decodedCoverage() != null) {
                            var spans = node.putArray("decodedCoverageV2");
                            for (var span : stream.decodedCoverage().intervals()) encodeInterval(spans.addObject(), span);
                        }
                        if ((includeDisplayAspect || stream.stillImage()) && stream.displayAspectRatio() != null) {
                            node.put("displayAspectV1", stream.displayAspectRatio());
                        }
                    });
            return JSON.writeValueAsString(root);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("cannot encode source facts", invalid);
        }
    }

    private static void encodeInterval(com.fasterxml.jackson.databind.node.ObjectNode node,
            ArtifactSourceFacts.PlaybackInterval interval) {
        node.put("startTicks", interval.start().ticks());
        node.put("startScale", interval.start().timeScale());
        node.put("endTicks", interval.end().ticks());
        node.put("endScale", interval.end().timeScale());
    }

    private static ArtifactSourceFacts.DecodedCoverage decodeCoverage(com.fasterxml.jackson.databind.JsonNode value) {
        if (value == null) return null;
        if (!value.isArray() || value.size() > ArtifactSourceFacts.DecodedCoverage.MAX_INTERVALS) {
            throw new IllegalArgumentException("invalid decoded source coverage");
        }
        var spans = new ArrayList<ArtifactSourceFacts.PlaybackInterval>();
        for (var element : value) spans.add(decodePlayback(element));
        return new ArtifactSourceFacts.DecodedCoverage(spans);
    }

    private static ArtifactSourceFacts.PlaybackInterval decodePlayback(com.fasterxml.jackson.databind.JsonNode value) {
        if (value == null) return null;
        for (String name : List.of("startTicks", "startScale", "endTicks", "endScale")) {
            var number = value.path(name);
            if (!number.isIntegralNumber() || !number.canConvertToLong()) {
                throw new IllegalArgumentException("invalid source playback interval");
            }
        }
        return new ArtifactSourceFacts.PlaybackInterval(
                MediaTime.ofTicks(value.get("startTicks").longValue(), value.get("startScale").longValue()),
                MediaTime.ofTicks(value.get("endTicks").longValue(), value.get("endScale").longValue()));
    }

    private static ArtifactSourceFacts.NativePictureRaster decodeRaster(com.fasterxml.jackson.databind.JsonNode value) {
        if (value == null) return null;
        var width = value.path("width");
        var height = value.path("height");
        if (!width.isIntegralNumber() || !width.canConvertToInt() || !height.isIntegralNumber() || !height.canConvertToInt()) {
            throw new IllegalArgumentException("invalid native picture raster fact");
        }
        var display = value.get("uprightSquarePixels");
        if (display != null && !display.isBoolean()) throw new IllegalArgumentException("invalid picture display basis");
        return new ArtifactSourceFacts.NativePictureRaster(width.intValue(), height.intValue(),
                display == null ? null : display.booleanValue());
    }

    private static ArtifactSourceFacts decode(String value) {
        try {
            var root = JSON.readTree(value);
            if (root.path("version").asInt() != 1 || !root.path("durationTicks").isIntegralNumber()
                    || !root.path("durationScale").isIntegralNumber() || !root.path("streams").isArray()) {
                throw new IllegalArgumentException("invalid source facts");
            }
            var streams = new ArrayList<ArtifactSourceFacts.Stream>();
            for (var node : root.path("streams")) {
                var display = node.get("displayAspectV1");
                if (display != null && !display.isTextual()) {
                    throw new IllegalArgumentException("invalid source display aspect fact");
                }
                var still = node.get("stillImageV1");
                if (still != null && !still.isBoolean()) throw new IllegalArgumentException("invalid still-image fact");
                streams.add(new ArtifactSourceFacts.Stream(node.path("id").asText(),
                        ArtifactSourceFacts.Kind.valueOf(node.path("kind").asText()),
                        MediaTime.ofTicks(node.path("durationTicks").longValue(), node.path("durationScale").longValue()),
                        display == null ? null : display.textValue(), still != null && still.booleanValue(),
                        decodePlayback(node.get("playbackIntervalV1")), decodeCoverage(node.get("decodedCoverageV2")),
                        node.has("nativeSampleRate") ? node.path("nativeSampleRate").asInt() : null,
                        decodeRaster(node.get("nativePictureRasterV1")),
                        node.has("streamEvidenceV2") ? JSON.treeToValue(node.get("streamEvidenceV2"),
                                com.example.platform.artifact.contract.SourceStreamEvidence.class) : null));
            }
            ArtifactSourceFacts.StreamCounts counts = null;
            if (root.has("streamCountsV1")) {
                var raw = root.get("streamCountsV1");
                if (!raw.path("video").isInt() || !raw.path("audio").isInt()) {
                    throw new IllegalArgumentException("invalid source stream counts");
                }
                for (var key : java.util.List.of("video", "audio")) {
                    var count = root.path("streamCountsV1").path(key);
                    if (!count.isIntegralNumber() || !count.canConvertToInt()) {
                        throw new IllegalArgumentException("invalid source stream count");
                    }
                }
                counts = new ArtifactSourceFacts.StreamCounts(raw.get("video").intValue(), raw.get("audio").intValue());
            }
            return new ArtifactSourceFacts(MediaTime.ofTicks(root.path("durationTicks").longValue(),
                    root.path("durationScale").longValue()), streams, counts);
        } catch (Exception invalid) { throw new IllegalStateException("invalid persisted source facts", invalid); }
    }
}
