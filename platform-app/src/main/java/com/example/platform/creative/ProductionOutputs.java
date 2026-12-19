package com.example.platform.creative;

import com.example.platform.artifact.app.ArtifactApplicationQuery;
import com.example.platform.artifact.app.ArtifactScope;
import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.config.render.OutputFormat;
import com.example.platform.config.render.RenderJobExtentHttpRequest;
import com.example.platform.config.render.RenderJobSubmissionHttpRequest;
import com.example.platform.config.render.RevisionRenderSubmissionService;
import com.example.platform.creative.ProductionSets.ProductionDraft;
import com.example.platform.creative.ProductionSets.ArticleSelection;
import com.example.platform.creative.ProductionSets.FilmChoice;
import com.example.platform.delivery.app.DeliveryService;
import com.example.platform.render.api.request.RenderInitiator;
import com.example.platform.render.app.RenderJobService;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Persist the intent before crossing the Render boundary. A crash reuses its exact reservation. */
@Service
public class ProductionOutputs {
    public enum Slot { HTML, MP4 }
    public enum OutputAction { STATUS, PREPARE, RETRY }
    @Schema(requiredProperties={"approval","slot","action","observed"})
    public record OutputRequest(Pin approval, Slot slot, OutputAction action, String observed) {}
    @Schema(oneOf={HtmlOutput.class,FilmOutput.class})
    public sealed interface ProductionOutput permits HtmlOutput, FilmOutput {}
    public record HtmlOutput(String tenant,String project,Pin approval,Slot slot,String specification,
            ArticleSelection revision,String operation,String job,String status,String artifact,
            String delivery,long bytes,String sha256) implements ProductionOutput {
        public HtmlOutput { require(slot==Slot.HTML && revision!=null && job.isEmpty()); }
    }
    public record FilmOutput(String tenant,String project,Pin approval,Slot slot,String specification,
            FilmChoice revision,String operation,String job,String status,String artifact,
            String delivery,long bytes,String sha256) implements ProductionOutput {
        public FilmOutput { require(slot==Slot.MP4 && revision!=null); }
    }
    record Intent(String owner, UUID operation, UUID reservation, String job) {
        Intent accepted(String observed,String acceptedJob) {
            require(operation.toString().equals(observed) && !acceptedJob.isBlank());
            if (job.isEmpty()) return new Intent(owner,operation,reservation,acceptedJob);
            require(job.equals(acceptedJob));
            return this;
        }
    }
    private static final ProjectCreativeVersions.Family<Intent> OUTPUT =
            new ProjectCreativeVersions.Family<>("PRODUCTION_OUTPUT",Intent.class,true);
    private static final Set<String> FAILED = Set.of("FAILED","REJECTED","CANCELLED");
    private final TransactionTemplate tx;
    private final ProjectCreativeVersions versions;
    private final TimelineProjectAuthorizationService access;
    private final TimelineRevisionQueries revisions;
    private final IllustratedArticles articles;
    private final RevisionRenderSubmissionService renders;
    private final RenderJobService jobs;
    private final DeliveryService deliveries;
    private final ArtifactApplicationQuery artifacts;

    public ProductionOutputs(PlatformTransactionManager manager,ProjectCreativeVersions versions,
            TimelineProjectAuthorizationService access,TimelineRevisionQueries revisions,
            IllustratedArticles articles,RevisionRenderSubmissionService renders,RenderJobService jobs,
            DeliveryService deliveries,ArtifactApplicationQuery artifacts) {
        this.tx=new TransactionTemplate(manager);
        this.versions=versions;
        this.access=access;
        this.revisions=revisions;
        this.articles=articles;
        this.renders=renders;
        this.jobs=jobs;
        this.deliveries=deliveries;
        this.artifacts=artifacts;
    }

    private static void require(boolean valid) {
        if (!valid) throw new ResponseStatusException(HttpStatus.CONFLICT,"Refresh the approved output");
    }

    // Preserve the v1 stable fingerprint for already accepted submissions. Never expose its scalar key as a revision.
    private record Target(String tenant,String project,Pin approval,Slot slot,String spec,String revision,String digest) {
        ProductionOutput result(ProductionDraft draft,Intent intent,String status,String artifact,String delivery,long bytes,String sha) {
            String operation=intent==null ? "" : intent.operation().toString();
            return switch(slot) {
                case HTML -> new HtmlOutput(tenant,project,approval,slot,spec,draft.article().getFirst(),
                        operation,"",status,artifact,delivery,bytes,sha);
                case MP4 -> new FilmOutput(tenant,project,approval,slot,spec,draft.film().getFirst(),
                        operation,intent==null ? "" : intent.job(),status,artifact,delivery,bytes,sha);
            };
        }
        ProductionOutput pending(ProductionDraft draft,Intent intent,String status) {
            return result(draft,intent,status,"","",0,"");
        }
    }

    private Target target(String t,String p,OutputRequest request,ProductionDraft draft) {
        require(!draft.approval().isBlank());
        if (request.slot()==Slot.HTML) {
            var article=draft.article().getFirst().stored();
            articles.open(t,p,article);
            return new Target(t,p,request.approval(),Slot.HTML,"article.html.v1",
                    article.assetId()+":"+article.version(),article.contentDigest());
        }
        var film=draft.film().getFirst();
        require(revisions.findById(p,t,film.revisionId()).filter(r->film.digest().equals(r.contentHash())).isPresent());
        return new Target(t,p,request.approval(),Slot.MP4,"default:320x240:24/1:0-"+draft.endMillis(),
                film.revisionId(),film.digest());
    }

    // The transaction ends before dispatch. Compare the generation again before recording a job.
    private Intent reserve(Target target,String owner,OutputRequest request,String acceptedJob) {
        UUID id=UUID.nameUUIDFromBytes(owner.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        String t=target.tenant(),p=target.project();
        return tx.execute(transaction -> {
            versions.lockCreativeCommand(id);
            var rows=versions.entries(t,p,OUTPUT,id);
            var previous=rows.isEmpty()?null:versions.read(t,p,OUTPUT,rows.getFirst().pin());
            require(previous==null || previous.owner().equals(owner));
            if (request.action()==OutputAction.STATUS) return previous;
            Intent next;
            if (acceptedJob!=null) {
                require(previous!=null);
                next=previous.accepted(request.observed(),acceptedJob);
                if (next==previous) return previous;
            } else {
                if (request.action()==OutputAction.RETRY) {
                    require(previous!=null && previous.operation().toString().equals(request.observed())
                            && !previous.job().isEmpty()
                            && FAILED.contains(jobs.getByIdAndProject(t,p,previous.job()).status()));
                } else if (previous!=null) {
                    require(request.observed().isEmpty() || previous.operation().toString().equals(request.observed()));
                    return previous;
                } else require(request.observed().isEmpty());
                next=new Intent(owner,UUID.randomUUID(),UUID.randomUUID(),"");
            }
            versions.save(t,p,OUTPUT,id,rows.isEmpty()?0:rows.getFirst().pin().version(),"Production "+target.slot(),next);
            return next;
        });
    }

    public ProductionOutput resolve(String t,String p,OutputRequest request) {
        var actor=access.requireWrite(t,p);
        if (request.approval()==null || request.slot()==null || request.action()==null || request.observed()==null)
            throw new IllegalArgumentException("Missing output selection");
        var draft=versions.read(t,p,ProductionSets.SETS,request.approval());
        var target=target(t,p,request,draft);
        String owner=ReviewedContent.fingerprint(List.of(actor.actorId(),target));
        var intent=reserve(target,owner,request,null);
        if (intent==null) return target.pending(draft,null,"NEW");
        if (request.slot()==Slot.HTML) {
            var pin=draft.article().getFirst().stored();
            var receipt=request.action()==OutputAction.STATUS
                    ? articles.exportReceipt(t,p,intent.operation()) : articles.export(t,p,intent.operation(),pin);
            if (receipt==null) return target.pending(draft,intent,"RESERVED");
            require(receipt.revision().equals(pin) && receipt.delivery()!=null);
            var html=receipt.delivery();
            return target.result(draft,intent,"READY",html.artifactId(),intent.operation().toString(),html.byteLength(),html.digest());
        }
        if (intent.job().isEmpty()) {
            if (request.action()==OutputAction.STATUS) return target.pending(draft,intent,"RESERVED");
            var extent=new RenderJobExtentHttpRequest(0L,(long)draft.endMillis(),24,1,320,240);
            var body=new RenderJobSubmissionHttpRequest(target.revision(),extent,OutputFormat.MP4,"default");
            String operation=intent.operation().toString();
            var accepted=renders.submit(body,extent.toExtent(),RenderInitiator.from(actor),"production-"+intent.reservation());
            intent=reserve(target,owner,new OutputRequest(request.approval(),Slot.MP4,OutputAction.PREPARE,operation),
                    accepted.response().renderJobId());
        }
        var job=jobs.getByIdAndProject(t,p,intent.job());
        if (!"COMPLETED".equals(job.status())) return target.pending(draft,intent,job.status());
        String key="production-"+intent.reservation();
        var view=request.action()==OutputAction.STATUS ? deliveries.findSelection(p,key)
                : deliveries.create(p,job.id(),null,key).delivery();
        if (view==null) return target.pending(draft,intent,"COMPLETED");
        require(job.id().equals(view.sourceRenderJobId()) && p.equals(view.projectId())
                && target.revision().equals(view.timelineRevisionId()) && "READY".equals(view.status()));
        var artifact=artifacts.findArtifact(new ArtifactScope(t,p,job.id()),new ArtifactId(view.artifactId())).orElseThrow();
        access.requireWrite(t,p);
        return target.result(draft,intent,"READY",view.artifactId(),view.deliveryId(),
                artifact.byteLength(),artifact.contentDigest().canonicalValue());
    }
}
