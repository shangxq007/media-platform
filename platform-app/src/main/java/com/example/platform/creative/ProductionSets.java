package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.ProjectCreativeVersions.Entry;
import com.example.platform.creative.ProjectCreativeVersions.Family;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Only selections and command receipts are owned here. Source documents never move. */
@Service
@Transactional
public class ProductionSets {
    @Schema(requiredProperties={"boardId","version","contentDigest"})
    public record BoardChoice(UUID boardId, int version, String contentDigest) {}
    @Schema(requiredProperties={"revisionId","digest"})
    public record FilmChoice(String revisionId, String digest) {}
    public record BriefSelection(UUID assetId,int version,String contentDigest) {
        public BriefSelection { new Pin(assetId,version,contentDigest); }
        Pin stored() { return new Pin(assetId,version,contentDigest); }
    }
    public record ArticleSelection(UUID assetId,int version,String contentDigest) {
        public ArticleSelection { new Pin(assetId,version,contentDigest); }
        Pin stored() { return new Pin(assetId,version,contentDigest); }
    }
    @Schema(requiredProperties={"title","approval","endMillis","brief","article","board","film"})
    public record ProductionDraft(String title, String approval, int endMillis, BriefSelection brief, List<ArticleSelection> article,
                                  List<BoardChoice> board, List<FilmChoice> film) {
        public ProductionDraft {
            if (endMillis < 1 || title == null || title.isBlank() || title.length() > 120 || approval == null ||
                    approval.length() > 100 || (!approval.isEmpty() && approval.isBlank()) || brief == null ||
                    article == null || board == null || film == null ||
                    article.stream().anyMatch(java.util.Objects::isNull) ||
                    board.stream().anyMatch(java.util.Objects::isNull) ||
                    film.stream().anyMatch(java.util.Objects::isNull) ||
                    article.size() > 1 || board.size() > 1 || film.size() > 1 ||
                    (!approval.isEmpty() && (article.isEmpty() || film.isEmpty())))
                throw new IllegalArgumentException("Check brief, title and delivery slots");
        }
    }
    @Schema(requiredProperties={"id","expected","operation","draft"})
    public record ProductionCommand(UUID id, int expected, UUID operation, ProductionDraft draft) {
        public ProductionCommand {
            if (id == null || expected < 0 || operation == null || draft == null)
                throw new IllegalArgumentException("Check command identity");
        }
    }
    @Schema(requiredProperties={"command","review"})
    public record ProductionConfirmation(ProductionCommand command, String review) {}
    @Schema(requiredProperties={"field","source","digest","detail"})
    public record ProductionInput(String field, String source, String digest, String detail) {}
    @Schema(requiredProperties={"review","inputs","heads"})
    public record ProductionReview(String review, List<ProductionInput> inputs, List<String> heads) {}
    @Schema(requiredProperties={"pin","draft"})
    public record ProductionVersion(Pin pin, ProductionDraft draft) {}
    @Schema(requiredProperties={"history","briefs","articles","boards","films","archived","historical"})
    public record ProductionCatalog(List<ProductionVersion> history, List<Entry> briefs, List<Entry> articles,
                                    List<BoardChoice> boards, List<FilmChoice> films, List<BoardChoice> archived, List<FilmChoice> historical) {}
    private record Receipt(String actor, String intent, Pin saved) {}
    private record Closed(String actor) {}
    private static final Family<Closed> CLOSED = new Family<>("PRODUCTION_CLOSED", Closed.class);
    static final Family<ProductionDraft> SETS = new Family<>("PRODUCTION_SET", ProductionDraft.class, true);
    private static final Family<Receipt> RECEIPTS = new Family<>("PRODUCTION_RECEIPT", Receipt.class);
    private final TimelineProjectAuthorizationService access;
    private final ProjectCreativeVersions assets;
    private final IllustratedArticles articles;
    private final StoryboardLibrary boards;
    private final TimelineRevisionQueries revisions;
    private final StoryboardUses uses;

    public ProductionSets(TimelineProjectAuthorizationService access, ProjectCreativeVersions assets,
                          IllustratedArticles articles, StoryboardLibrary boards,
                          TimelineRevisionQueries revisions, StoryboardUses uses) {
        this.access = access;
        this.assets = assets;
        this.articles = articles;
        this.boards = boards;
        this.revisions = revisions;
        this.uses = uses;
    }

    private static BoardChoice choice(StoryboardLibrary.Version v) {
        return new BoardChoice(v.boardId(), v.version(), v.contentDigest());
    }

    public ProductionCatalog catalog(String t, String p) {
        access.requireWrite(t,p);
        var history = assets.entries(t,p,SETS,null).stream()
                .map(e -> new ProductionVersion(e.pin(), assets.read(t,p,SETS,e.pin()))).toList();
        var library = boards.list(t,p);
        var recent = revisions.listHistory(p,t,100).stream().map(r -> new FilmChoice(r.id(),r.contentHash())).toList();
        var older = history.stream().flatMap(v -> v.draft().film().stream()).distinct()
                .filter(f -> !recent.contains(f) && revisions.findById(p,t,f.revisionId())
                        .filter(r -> r.contentHash().equals(f.digest())).isPresent()).toList();
        var archived = history.stream().flatMap(v -> v.draft().board().stream()).distinct()
                .filter(b -> library.stream().anyMatch(row -> row.archived() && row.boardId().equals(b.boardId())))
                .filter(b -> b.equals(choice(boards.read(t,p,b.boardId(),b.version())))).toList();
        return new ProductionCatalog(history, assets.entries(t,p,BriefRecords.BRIEF_RUN,null), articles.history(t,p),
                library.stream().filter(b -> !b.archived())
                        .flatMap(b -> boards.versions(t,p,b.boardId()).stream()).map(ProductionSets::choice).toList(),
                recent, archived, older);
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Selections changed. Review again.");
    }

    private static ProductionInput image(String field, IllustratedArticles.Image image) {
        return new ProductionInput(field,image.artifactId(),image.digest(),"标签 v" + image.labelVersion());
    }

    private static ProductionInput source(String field, StoryboardDraft.Source source) {
        return new ProductionInput(field,source.artifactId(),source.contentDigest(),source.streamId());
    }

    public ProductionReview preview(String t, String p, ProductionCommand command) {
        var actor = access.requireWrite(t,p).actorId();
        var history = assets.entries(t,p,SETS,command.id());
        if ((history.isEmpty() ? 0 : history.getFirst().pin().version()) != command.expected()) throw conflict();
        var draft = command.draft();
        var run = assets.read(t,p,BriefRecords.BRIEF_RUN,draft.brief().stored());
        var inputs = new ArrayList<ProductionInput>();
        var heads = new ArrayList<String>();
        inputs.add(image("简报 · 插图",run.assignment().image()));
        inputs.add(pin("模板",run.assignment().publication()));
        inputs.add(pin("简报标记",run.brief()));
        var template = assets.read(t,p,BriefRecords.BRIEF_TEMPLATE,run.assignment().publication());
        inputs.add(new ProductionInput("流程定义",template.definitionId(),template.planDigest(),"v" + template.version()));
        for (var stage : List.of(template.article(),template.board()))
            inputs.add(new ProductionInput("提示 · " + stage.name(),stage.templateId(),stage.version(),
                    "模板风格 · " + stage.style()));
        inputs.add(pin("素材",run.assignment().source()));
        for (var article : draft.article()) {
            var edition = articles.open(t,p,article.stored());
            inputs.add(image("图文 · 插图",edition.document().image()));
            heads.add("图文 v" + assets.versions(t,p,ProjectCreativeVersions.Kind.ARTICLE,article.assetId())
                    .getFirst().pin().version() + " · 标签 v" + edition.currentLabelVersion());
        }
        for (var board : draft.board()) {
            var selected = boards.read(t,p,board.boardId(),board.version());
            if (!choice(selected).equals(board)) throw conflict();
            var current = boards.list(t,p).stream().filter(b -> b.boardId().equals(board.boardId()))
                    .findFirst().orElseThrow(ProductionSets::conflict);
            heads.add((current.archived() ? "已归档分镜 v" : "分镜 v") + current.currentVersion());
            for (var card : selected.draft().cards())
                if (card.reference() != null) inputs.add(source("卡片 " + card.id(),card.reference()));
            for (var candidate : selected.draft().candidates())
                inputs.add(source("候选 " + candidate.id(),candidate.source()));
        }
        for (var film : draft.film()) {
            var trace = uses.trace(t,p,film.revisionId());
            if (!trace.revisionDigest().equals(film.digest())) throw conflict();
            heads.add("时间线 " + revisions.findHead(p,t).map(r -> r.id()).orElse("—"));
            for (var clip : trace.pictures())
                inputs.add(new ProductionInput("片段 " + clip.trackId() + "/" + clip.clipId(),
                        clip.artifactId(),clip.sourceDigest(),clip.streamId() + " · " + clip.lineage()));
        }
        return new ProductionReview(ReviewedContent.fingerprint(List.of(t,p,actor,command,inputs,heads)),inputs,heads);
    }

    private static ProductionInput pin(String field, Pin pin) {
        return new ProductionInput(field,pin.assetId().toString(),pin.contentDigest(),"v" + pin.version());
    }

    private Receipt prior(String t, String p, UUID operation) {
        var actor = access.requireWrite(t,p).actorId();
        var entries = assets.entries(t,p,RECEIPTS,operation);
        if (entries.isEmpty()) return null;
        var receipt = assets.read(t,p,RECEIPTS,entries.getFirst().pin());
        if (!actor.equals(receipt.actor())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return receipt;
    }

    public Pin receipt(String t, String p, UUID operation) {
        var receipt = prior(t,p,operation);
        if (receipt == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return receipt.saved();
    }

    /** Serializes with confirm even before the first receipt exists. Never unpins a saved selection. */
    public boolean close(String t, String p, UUID operation) {
        var actor = access.requireWrite(t,p).actorId();
        assets.lockCreativeCommand(operation);
        if (prior(t,p,operation) != null) return false;
        var existing = assets.entries(t,p,CLOSED,operation);
        if (existing.isEmpty()) {
            assets.save(t,p,CLOSED,operation,0,"Closed production command",new Closed(actor));
        } else if (!assets.read(t,p,CLOSED,existing.getFirst().pin()).actor().equals(actor)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return true;
    }

    public Pin confirm(String t, String p, ProductionConfirmation confirmation) {
        var actor = access.requireWrite(t,p).actorId();
        var command = confirmation.command();
        if (command == null || confirmation.review() == null)
            throw new IllegalArgumentException("Missing preview");
        var intent = ReviewedContent.fingerprint(confirmation);
        assets.lockCreativeCommand(command.operation());
        var previous = prior(t,p,command.operation());
        if (previous != null) {
            if (!intent.equals(previous.intent())) throw conflict();
            return previous.saved();
        }
        if (!assets.entries(t,p,CLOSED,command.operation()).isEmpty()) throw conflict();
        if (!preview(t,p,command).review().equals(confirmation.review())) throw conflict();
        var saved = assets.save(t,p,SETS,command.id(),command.expected(),command.draft().title(),command.draft());
        assets.save(t,p,RECEIPTS,command.operation(),0,"Production",new Receipt(actor,intent,saved));
        return saved;
    }
}
