package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.ProductionSets.*;
import com.example.platform.creative.StoryboardUses.PlacementTrace;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.TimelineRevisionDiff;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Review domain revisions without editing their contents. One application creates one unapproved draft. */
@Service
@Transactional
public class ProductionUpdates {
    public enum Choice { KEEP, DECLINE, DEFER, APPLY }
    @Schema(requiredProperties={"base","review","choice"})
    public record UpdateDecision(Pin base,String review,Choice choice) {}
    @Schema(requiredProperties={"review","location","before","after","impact","applicable","state"})
    public record ProductionChange(String review,String location,String before,String after,String impact,
                                   boolean applicable,String state) {}
    @Schema(requiredProperties={"changes"})
    public record ProductionChanges(List<ProductionChange> changes) {}
    private record Decision(String binding,Choice choice,Pin result) {}
    private record Option(ProductionChange view,UUID key,String binding,int prior,ProductionDraft replacement) {}
    private static final ProjectCreativeVersions.Family<Decision> DECISIONS =
            new ProjectCreativeVersions.Family<>("PRODUCTION_USE",Decision.class,true);

    private final TimelineProjectAuthorizationService access;
    private final ProjectCreativeVersions versions;
    private final IllustratedArticles articles;
    private final TimelineRevisionQueries revisions;
    private final TimelineRevisionDiff diff;
    private final StoryboardUses uses;
    private final ProductionSets sets;

    public ProductionUpdates(TimelineProjectAuthorizationService access,ProjectCreativeVersions versions,
            IllustratedArticles articles,TimelineRevisionQueries revisions,TimelineRevisionDiff diff,
            StoryboardUses uses,ProductionSets sets) {
        this.access=access;
        this.versions=versions;
        this.articles=articles;
        this.revisions=revisions;
        this.diff=diff;
        this.uses=uses;
        this.sets=sets;
    }

    public ProductionChanges changes(String t,String p,Pin base) {
        return new ProductionChanges(options(t,p,base).stream().map(Option::view).toList());
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"Refresh the affected use");
    }

    public Pin decide(String t,String p,UpdateDecision decision) {
        access.requireWrite(t,p);
        Pin base=Objects.requireNonNull(decision.base());
        versions.lockCreativeCommand(base.assetId());
        var draft=versions.read(t,p,ProductionSets.SETS,base);
        for (var a:draft.article()) versions.lockArticleHead(t,p,a.assetId());
        var option=options(t,p,base).stream().filter(o->o.view.review().equals(decision.review()))
                .findFirst().orElseThrow(ProductionUpdates::stale);
        if (decision.choice()==null || !List.of("OPEN","DEFER").contains(option.view.state())) throw stale();
        Pin result=base;
        if (decision.choice()==Choice.APPLY) {
            if (!option.view.applicable()) throw stale();
            var command=new ProductionCommand(base.assetId(),base.version(),UUID.randomUUID(),option.replacement());
            var review=sets.preview(t,p,command);
            result=sets.confirm(t,p,new ProductionConfirmation(command,review.review()));
        }
        versions.save(t,p,DECISIONS,option.key,option.prior,"Production use",
                new Decision(option.binding,decision.choice(),result));
        return result;
    }

    private record Review(String tenant,String project,String actor,Pin base,Pin head,String articleHead,String timelineHead) {}
    private Option option(Review r,String location,String before,String after,String impact,Object evidence,
                          ProductionDraft replacement) {
        String binding=ReviewedContent.fingerprint(List.of(r.tenant,r.project,r.actor,r.base,location,evidence));
        UUID key=UUID.nameUUIDFromBytes(binding.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        var entries=versions.entries(r.tenant,r.project,DECISIONS,key);
        int prior=0;
        String state="OPEN";
        if (!entries.isEmpty()) {
            var pin=entries.getFirst().pin();
            var saved=versions.read(r.tenant,r.project,DECISIONS,pin);
            if (!saved.binding.equals(binding)) throw stale();
            state=saved.choice.name();
            prior=pin.version();
        }
        var token=ReviewedContent.fingerprint(List.of(binding,r,prior,before,after,impact));
        boolean applicable=replacement!=null && r.head.equals(r.base);
        return new Option(new ProductionChange(token,location,before,after,impact,applicable,state),
                key,binding,prior,replacement);
    }

    private List<Option> options(String t,String p,Pin base) {
        String actor=access.requireWrite(t,p).actorId();
        var d=versions.read(t,p,ProductionSets.SETS,base);
        var head=versions.entries(t,p,ProductionSets.SETS,base.assetId()).getFirst().pin();
        var film=revisions.findHead(p,t);
        var article=d.article().stream().findFirst().map(a->versions.versions(t,p,
                ProjectCreativeVersions.Kind.ARTICLE,a.assetId()).getFirst().pin());
        var r=new Review(t,p,actor,base,head,article.map(Pin::contentDigest).orElse(""),
                film.map(x->x.id()+"/"+x.contentHash()).orElse(""));
        var result=new ArrayList<Option>();
        if (article.isPresent()) {
            var selected=d.article().getFirst();
            var next=article.get();
            var old=articles.open(t,p,selected.stored()).document();
            var updated=articles.open(t,p,next).document();
            if (!old.image().equals(updated.image()) && next.version()>selected.version()) {
                boolean onlyImage=old.title().equals(updated.title()) && old.paragraphs().equals(updated.paragraphs());
                var pick=new ArticleSelection(next.assetId(),next.version(),next.contentDigest());
                var change=new ProductionDraft(d.title(),"",d.endMillis(),d.brief(),List.of(pick),d.board(),d.film());
                result.add(option(r,"图文 · 插图","v"+selected.version()+" · "+old.image().artifactId(),
                        "v"+next.version()+" · "+updated.image().artifactId(),
                        onlyImage?"仅 HTML 插图改变。手写正文、简报原图和影片保留。":"正文也已变化，需返回图文编辑器复核。",
                        List.of(selected,pick,old.image(),updated.image()),onlyImage?change:null));
            }
        }
        if (!d.film().isEmpty() && film.isPresent()) {
            var latest=film.get();
            var previous=d.film().getFirst();
            if (!latest.id().equals(previous.revisionId()))
                filmOptions(result,r,d,previous,new FilmChoice(latest.id(),latest.contentHash()));
        }
        return result;
    }

    private String snapshot(Review r,FilmChoice film) {
        return revisions.getRevisionSnapshotPayload(r.project,r.tenant,film.revisionId())
                .orElseThrow(ProductionUpdates::stale).canonicalTimelineJson();
    }

    private static String describe(PlacementTrace use) {
        return use.artifactId()+" · "+use.streamId()+" · "+use.sourceRange().start()+"–"+use.sourceRange().end();
    }

    private void filmOptions(List<Option> result,Review r,ProductionDraft d,FilmChoice from,FilmChoice to) {
        var prior=uses.trace(r.tenant,r.project,from.revisionId());
        var current=uses.trace(r.tenant,r.project,to.revisionId());
        if (!from.digest().equals(prior.revisionDigest()) || !to.digest().equals(current.revisionDigest())) throw stale();
        var compare=diff.compare(snapshot(r,from),snapshot(r,to));
        var changed=compare.entities().stream().filter(e->e.kind().equals("clip")).toList();
        if (!compare.supported() || changed.size()!=1 || !changed.getFirst().action().equals("modified")
                || compare.summary().totalTrackChanges()!=0
                || compare.entities().stream().anyMatch(e->!Set.of("clip","asset","track").contains(e.kind())
                    || e.kind().equals("asset") && !e.action().equals("added"))) return;
        var id=changed.getFirst().entityId();
        var target=current.pictures().stream().filter(x->x.clipId().equals(id)).findFirst();
        var source=prior.pictures().stream().filter(x->x.clipId().equals(id)).findFirst();
        if (source.isEmpty() || target.isEmpty()) return;
        var before=source.get();
        var after=target.get();
        if (!before.trackId().equals(after.trackId()) || !before.placement().equals(after.placement())) return;
        var edited=new ProductionDraft(d.title(),"",d.endMillis(),d.brief(),d.article(),d.board(),List.of(to));
        for (var use:prior.pictures()) {
            if (!use.artifactId().equals(before.artifactId()) || !use.sourceDigest().equals(before.sourceDigest())) continue;
            boolean direct=use.clipId().equals(id) && use.trackId().equals(before.trackId());
            result.add(option(r,"影片 · "+use.trackId()+" / "+use.clipId(),describe(use),describe(after),
                    direct?"采用编辑器已确认的这一处变化，更新 MP4。其他位置和图文不变。":
                    "同源位置，仍保留原剪辑。如需同样替换，请在编辑器单独确认。",
                    List.of(from,to,use.trackId(),use.clipId(),use.sourceDigest(),after.sourceDigest()),direct?edited:null));
        }
    }
}
