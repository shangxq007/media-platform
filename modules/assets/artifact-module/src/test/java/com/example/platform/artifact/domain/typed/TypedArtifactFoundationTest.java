package com.example.platform.artifact.domain.typed;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class TypedArtifactFoundationTest {
  private final ObjectMapper json = new ObjectMapper();
  @Test void taxonomyCoversAllSupportedKinds() {
    // Independent wire names from contracts/http/media-api/openapi.base.yaml.
    assertThat(LogicalArtifactKind.values()).extracting(Enum::name).containsExactlyInAnyOrder(
        "VIDEO", "AUDIO", "IMAGE", "THUMBNAIL", "SUBTITLE", "TRANSCRIPT", "STRUCTURED_TEXT",
        "DOCUMENT", "MARKDOWN", "LATEX", "PRESENTATION", "ANKI_DECK", "MIND_MAP", "THREE_D_SCENE", "GENERIC_BINARY");
  }

  @Test void invalidFactsReturnLocatedErrorsAndDefaultsUseTheSameTypes() {
    var req = new ArtifactRequirement(Set.of(LogicalArtifactKind.VIDEO), Set.of("video/mp4"),
        Set.of("mp4"), Set.of("h264"), new VersionRange(">=1"), 1, 1);
    var type = ParameterDefinition.ParameterType.INTEGER;
    assertThatThrownBy(() -> new ParameterDefinition("width", type, false, json.getNodeFactory().textNode("8")))
        .isInstanceOf(IllegalArgumentException.class);
    var param = new ParameterDefinition("width", type, false, json.getNodeFactory().numberNode(8));
    var c = new ConversionContract("c", "1", req, req, List.of(param), ExecutionMode.ASYNC,
        Determinism.DETERMINISTIC, Cardinality.ONE_TO_ONE, new ConversionContract.ResourceEstimate(1, "render"),
        new ConversionContract.RetryPolicy(true, 2, true), null);
    var digest = com.example.platform.shared.digest.ContentDigest.sha256("a".repeat(64));
    var input = new TypedArtifact("a", "t", "w", LogicalArtifactKind.VIDEO, null, "video/mp4", "h264", "1",
        null, digest, "ref-a", null, null, java.time.Instant.EPOCH);
    var output = new TypedArtifact("b", "t", "w", LogicalArtifactKind.VIDEO, "mp4", "video/mp4", null, "1",
        null, digest, "ref-b", null, null, java.time.Instant.EPOCH);
    var errors = TypedArtifactValidator.validate(c, List.of(input), List.of(output),
        json.createObjectNode().put("width", "8").put("extra", true), "t", "w", "1");
    assertThat(errors).extracting(TypedArtifactValidationError::code, TypedArtifactValidationError::location)
        .containsExactly(tuple("INPUT_INCOMPATIBLE", "inputs[0]"), tuple("OUTPUT_INCOMPATIBLE", "outputs[0]"),
                tuple("PARAMETER_TYPE_INVALID", "parameters.width"), tuple("PARAMETER_UNSUPPORTED", "parameters.extra"));
    assertThat(errors).allSatisfy(e -> assertThat(e.message()).isNotBlank());
    var noContract = TypedArtifactValidator.validate(null, null, null, null, "t", "w", "1");
    assertThatThrownBy(noContract::clear).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> new TypedArtifact("a", "t", "w", LogicalArtifactKind.VIDEO, null, "video/mp4", "h264",
        "1", null, digest, " ", null, null, java.time.Instant.EPOCH)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test void versionBoundsAreDecimalAndDoNotOverflow() {
    var range = new VersionRange(">=1.2<=2");
    for (String invalid : List.of("1.", ".1", "+2", "1.2.bad", "1..5", "99999999999999999999")) {
      assertThat(range.accepts(invalid)).as(invalid).isFalse();
    }
    assertThat(range.accepts("001.02.000")).isTrue();
    assertThat(range.accepts("2.0")).isTrue();
    assertThat(new VersionRange(">=4294967296").accepts("4294967297")).isTrue();
  }

  @Test void mutableInputAndAccessorCannotChangeTheSpecificationOrDefault() {
    var tree = json.createObjectNode().put("quality", 90);
    var defaultParam = new ParameterDefinition("settings", ParameterDefinition.ParameterType.OBJECT, false, tree);
    var sources = List.of("b", "a");
    var digest = ConversionSpecification.fingerprint("c", "1", sources, tree);
    assertThat(digest).isEqualTo("3a7735d0e890700d4ac50ea5b14bad6cbf0e33e3aaf1bdfdb4c33d85b933739d");
    var spec = new ConversionSpecification("id", "t", "w", "actor", sources, tree, "c", "1", "scope",
            null, null, digest, List.of(), "actor", java.time.Instant.EPOCH);
    tree.removeAll();
    ((com.fasterxml.jackson.databind.node.ObjectNode) spec.normalizedParameters()).removeAll();
    ((com.fasterxml.jackson.databind.node.ObjectNode) defaultParam.defaultValue()).removeAll();
    assertThat(defaultParam.defaultValue().get("quality").intValue()).isEqualTo(90);
    assertThat(ConversionSpecification.fingerprint("c", "1", sources, spec.normalizedParameters())).isEqualTo(digest);
  }
  @Test void versionRangesFailClosed(){assertThat(new VersionRange(">=1.2<=2.0").accepts("1.5")).isTrue();assertThat(new VersionRange(">=1.2").accepts("1.1")).isFalse();assertThatThrownBy(()->new VersionRange("1.*")).isInstanceOf(IllegalArgumentException.class);}
  @Test void fingerprintIsOrderIndependentForSources(){var p=json.createObjectNode().put("quality",90);assertThat(ConversionSpecification.fingerprint("c","1",List.of("b","a"),p)).isEqualTo(ConversionSpecification.fingerprint("c","1",List.of("a","b"),p));}
  @Test void fingerprintIsOrderIndependentForParameterObjects(){var a=json.createObjectNode().put("z",1).put("a",2);var b=json.createObjectNode().put("a",2).put("z",1);assertThat(ConversionSpecification.fingerprint("c","1",List.of("a"),a)).isEqualTo(ConversionSpecification.fingerprint("c","1",List.of("a"),b));}
  @Test void validatorRejectsScopeAndParameterErrors(){var req=new ArtifactRequirement(Set.of(LogicalArtifactKind.VIDEO),Set.of("video/mp4"),Set.of("mp4"),Set.of("h264"),new VersionRange(">=1"),1,1);var c=new ConversionContract("c","1",req,req,List.of(new ParameterDefinition("width",ParameterDefinition.ParameterType.INTEGER,true,null)),ExecutionMode.ASYNC,Determinism.DETERMINISTIC,Cardinality.ONE_TO_ONE,new ConversionContract.ResourceEstimate(1,"render"),new ConversionContract.RetryPolicy(true,2,true),null);var a=new TypedArtifact("a","t1","w1",LogicalArtifactKind.VIDEO,"mp4","video/mp4","h264","1",new ArtifactTechnicalProperties(null,1920,1080,null,"h264",null,null),com.example.platform.shared.digest.ContentDigest.sha256("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),"storage://a",null,null,java.time.Instant.EPOCH);var errors=TypedArtifactValidator.validate(c,List.of(a),List.of(a),json.createObjectNode(),"t2","w1","0");assertThat(errors).extracting(TypedArtifactValidationError::code).contains("STALE_CONTRACT_VERSION","CROSS_TENANT_REFERENCE","PARAMETER_REQUIRED");}
  @Test void identityGuardRejectsDuplicateAndMissingStorageFacts(){var a=new TypedArtifact("a","t","w",LogicalArtifactKind.IMAGE,"png","image/png",null,"1",null,com.example.platform.shared.digest.ContentDigest.sha256("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"),"storage://a",null,null,java.time.Instant.EPOCH);var errors=ArtifactIdentityGuard.validateUniqueAndScoped(List.of(a,a),"t","w","inputs");assertThat(errors).extracting(TypedArtifactValidationError::code).contains("DUPLICATE_ARTIFACT_ID");}
  @Test void mediaDetailsAreArtifactKeyedAndValidateFacts(){assertThatThrownBy(()->new MediaArtifactDetails("a","video","mp4","video/mp4","h264",null,0,1080,null,List.of(),null,null,null,null,null)).isInstanceOf(IllegalArgumentException.class);assertThat(new MediaArtifactDetails("a","video","mp4","video/mp4","h264",null,1920,1080,"24",List.of(new MediaArtifactDetails.Track("VIDEO","h264",0,null)),"bt709",null,null,null,null).artifactId()).isEqualTo("a");}
}
