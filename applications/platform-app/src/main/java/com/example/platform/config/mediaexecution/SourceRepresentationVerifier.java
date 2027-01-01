package com.example.platform.config.mediaexecution;

import com.example.platform.artifact.app.*;
import com.example.platform.artifact.contract.*;
import com.example.platform.artifact.domain.Artifact;
import com.example.platform.execution.planning.ArtifactCapabilityRequest;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import org.springframework.stereotype.Component;

/** Check the actual committed bytes before the existing publication fence may mark a generation complete. */
@Component
public class SourceRepresentationVerifier {
    private final ArtifactContentRead content;
    private final ArtifactSourceProbePort probe;
    private final ArtifactSourceFactsQuery facts;
    private final ArtifactRepresentationEvidence proofs;

    public SourceRepresentationVerifier(ArtifactContentRead content,ArtifactSourceProbePort probe,ArtifactSourceFactsQuery facts,
            ArtifactRepresentationEvidence proofs) {
        this.content=content; this.probe=probe; this.facts=facts; this.proofs=proofs;
    }

    public void verify(String tenant,String project,ArtifactCapabilityRequest request,Artifact output) throws IOException {
        var scope=new ArtifactProjectScope(tenant,project);
        var profile=request.representation();
        var original=request.source();
        var before=facts.findForRepresentation(tenant,project,original.artifactId(),original.contentDigest()).orElseThrow()
                .streams().stream().filter(s->s.streamId().equals(profile.streamId())).findFirst().orElseThrow().evidence();
        var media=content.readProjectArtifact(scope,output.artifactId());
        var scratch=Files.createTempFile("verify-source-representation-", ".mp4");
        try {
            Files.write(scratch,media.bytes());
            var after=probe.probe(output.artifactId(),scratch,media.contentType());
            if (after.counts()==null || after.counts().video()!=1 || after.counts().audio()!=0 || after.streams().size()!=1)
                throw new IOException("Representation must contain the selected picture only");
            var picture=after.streams().getFirst();
            var observed=picture.evidence();
            if (picture.nativePictureRaster()==null || !Boolean.TRUE.equals(picture.nativePictureRaster().uprightSquarePixels())
                    || picture.nativePictureRaster().width()!=profile.raster().width() || picture.nativePictureRaster().height()!=profile.raster().height())
                throw new IOException("Decoded representation geometry differs from its profile");
            verifyClock(before,observed);
            proofs.recordProof(scope,output.artifactId(),media.digest(),new ArtifactRepresentationEvidence.Proof(profile.purpose().name(),
                    original.artifactId().value(),original.contentDigest().canonicalValue(),profile.streamId(),media.digest().canonicalValue(),
                    before.nativeTimeBase(),Long.toString(before.samples().getFirst().pts()),observed.nativeTimeBase(),
                    Long.toString(observed.samples().getFirst().pts()),observed.samples().size(),profile.raster().width(),profile.raster().height(),
                    "same-frame-ordinal-and-half-open-native-interval-v1"));
        } finally { Files.deleteIfExists(scratch); }
    }

    static void verifyClock(SourceStreamEvidence src,SourceStreamEvidence out) throws IOException {
        if (src==null || out==null || src.samples()==null || out.samples()==null || src.samples().size()!=out.samples().size()
                || out.samples().isEmpty() || out.samples().getFirst().pts()!=0)
            throw new IOException("Representation changes the observed frame sequence or origin");
        var a=src.nativeTimeBase().split("/");
        var b=out.nativeTimeBase().split("/");
        var scaleIn=new BigInteger(a[0]).multiply(new BigInteger(b[1]));
        var scaleOut=new BigInteger(b[0]).multiply(new BigInteger(a[1]));
        var first=BigInteger.valueOf(src.samples().getFirst().pts());
        for (int i=0;i<src.samples().size();i++) {
            var x=src.samples().get(i);
            var y=out.samples().get(i);
            if (!BigInteger.valueOf(x.pts()).subtract(first).multiply(scaleIn).equals(BigInteger.valueOf(y.pts()).multiply(scaleOut))
                    || !BigInteger.valueOf(x.units()).multiply(scaleIn).equals(BigInteger.valueOf(y.units()).multiply(scaleOut)))
                throw new IOException("Representation changes native frame boundary " + i);
        }
    }
}
