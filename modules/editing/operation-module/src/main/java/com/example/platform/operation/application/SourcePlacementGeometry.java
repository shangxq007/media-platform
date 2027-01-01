package com.example.platform.operation.application;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.operation.operation.OperationParameters.AddMediaClipParameters;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import java.math.BigDecimal;
import java.math.RoundingMode;
import com.example.platform.timeline.canonical.TimelineDocument;

/** Capture the initial display fit as an ordinary editable per-placement transform. */
final class SourcePlacementGeometry {
    private SourcePlacementGeometry() {}

    static VideoTransform initial(ArtifactSourceFactsQuery facts,String tenant,String project,
            AddMediaClipParameters add,TimelineDocument base) {
        var binding=add.sourceBinding();
        var stream=facts.find(tenant,project,binding.artifactId(),binding.contentDigest()).stream()
                .flatMap(f->f.streams().stream()).filter(s->s.kind()==ArtifactSourceFacts.Kind.VIDEO
                        && s.streamId().equals(binding.mediaStreamId().value())).findFirst().orElse(null);
        if (stream==null || stream.evidence()==null || !stream.editableDisplayGeometry()) return VideoTransform.IDENTITY;
        var e=stream.evidence();
        if ((e.displayRotationDegrees()==null || e.displayRotationDegrees()==0)
                && (e.sampleAspectRatio()==null || "1:1".equals(e.sampleAspectRatio()))) return VideoTransform.IDENTITY;
        return fit(CompositionAspectRatio.fromKey(stream.displayAspectRatio()),base.getMetadata().effectiveCompositionAspectRatio());
    }

    static VideoTransform fit(CompositionAspectRatio source,CompositionAspectRatio composition) {
        long width=(long)source.numerator()*composition.denominator();
        long height=(long)source.denominator()*composition.numerator();
        int unit=VideoTransform.UNIT;
        int shorter=BigDecimal.valueOf(Math.min(width,height)).multiply(BigDecimal.valueOf(unit))
                .divide(BigDecimal.valueOf(Math.max(width,height)),0,RoundingMode.HALF_UP).intValueExact();
        int sx=width<height ? shorter : unit;
        int sy=height<width ? shorter : unit;
        return new VideoTransform((unit-sx)/2,(unit-sy)/2,sx,sy,0,0,unit,0,unit,unit);
    }
}
