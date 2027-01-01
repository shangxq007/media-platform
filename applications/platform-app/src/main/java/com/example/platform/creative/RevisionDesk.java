package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.IllustratedArticles.Document;
import com.example.platform.creative.ProjectCreativeVersions.Family;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.RevisionGraph;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.annotation.*;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Project history. A named alternative is an immutable edit over a pinned snapshot.
 * Disposition and source edges are not revision parents. */
@Service
@Transactional(readOnly = true)
public class RevisionDesk {
    public enum Domain { ARTICLE, BOARD }
    public enum Action {
        PROPOSE("source","edit"), REJECT("candidate"), ADOPT("candidate"), RESTORE("source"),
        LABELS("labels"), CONNECT("connection");
        public final Set<String> inputs;
        Action(String... inputs) { this.inputs = Set.of(inputs); }
        public boolean supports(Domain domain) {
            return this != LABELS && this != CONNECT || this == LABELS && domain == Domain.ARTICLE
                    || this == CONNECT && domain == Domain.BOARD;
        }
    }
    public enum Resolution { KEEP_AND_APPEND, REPLACE }
    public enum Problem { STALE_HEAD, STALE_DECISION, OPERATION_REUSED, OPERATION_CLOSED, INVALID_SELECTION }
    record Tenant(@com.fasterxml.jackson.annotation.JsonValue String value) { Tenant { require(!value.isBlank()); } }
    record Workspace(@com.fasterxml.jackson.annotation.JsonValue String value) { Workspace { require(!value.isBlank()); } }
    record Project(@com.fasterxml.jackson.annotation.JsonValue String value) { Project { require(!value.isBlank()); } }
    record Scope(Tenant tenant, Workspace workspace, Project project) {}
    record Occurrence(BoardRef board, UUID id) {
        Occurrence { require(id != null); }
        StoryboardDraft.Card find(StoryboardDraft draft) {
            return draft.cards().stream().filter(c -> c.id().equals(id)).findFirst()
                    .orElseThrow(() -> conflict(Problem.STALE_DECISION));
        }
    }
    public record ReviewField(String path, String value) {}
    public record RevisionPreview(String binding, Pin source, List<ReviewField> before, List<ReviewField> after) {}
    public record RevisionConfirmation(RevisionDecision intent, String binding) {
        public RevisionConfirmation { require(intent != null && binding != null && binding.matches("[a-f0-9]{64}")); }
    }
    static List<ReviewField> fields(Object document) {
        var entries = new ArrayList<ReviewField>();
        collect(ReviewedContent.value(document), "", entries);
        return List.copyOf(entries);
    }
    private static void collect(com.fasterxml.jackson.databind.JsonNode node, String path, List<ReviewField> entries) {
        if (node.isValueNode() || node.isEmpty()) entries.add(new ReviewField(path,node.toString()));
        else if (node.isObject()) node.fields().forEachRemaining(e ->
                collect(e.getValue(),path + "/" + e.getKey(),entries));
        else for (int index = 0; index < node.size(); index++) {
            var item = node.get(index);
            String child = path + "/" + index;
            if (path.equals("/cards")) {
                child = path + "/" + item.get("id").asText();
                entries.add(new ReviewField(child + "/order",Integer.toString(index+1)));
            }
            collect(item,child,entries);
        }
    }
    record ArticleId(UUID value) { ArticleId { Objects.requireNonNull(value); } }
    record BoardId(UUID value) { BoardId { Objects.requireNonNull(value); } }
    public sealed interface RevisionPin permits ArticlePin, BoardPin {
        UUID assetId();
        int version();
        String contentDigest();
    }
    public record ArticlePin(UUID assetId, int version, String contentDigest) implements RevisionPin {
        public ArticlePin { new Pin(assetId,version,contentDigest); }
        Pin stored() { return new Pin(assetId,version,contentDigest); }
    }
    public record BoardPin(UUID assetId, int version, String contentDigest) implements RevisionPin {
        public BoardPin { new Pin(assetId,version,contentDigest); }
    }
    record ArticleRef(Scope scope, ArticleId article, ArticlePin pin) {
        ArticleRef { require(article.value().equals(pin.assetId())); }
    }
    record BoardRef(Scope scope, BoardId board, BoardPin pin) {
        BoardRef { require(board.value().equals(pin.assetId())); }
    }
    public record Operation(UUID value) { public Operation { Objects.requireNonNull(value); } }
    public record RevisionPoint(Pin pin, String title, List<String> paragraphs, List<ShotNote> shots,
                                IllustratedArticles.Image image, List<String> labels, List<ReviewField> fields) {}
    public record ShotNote(UUID card, String shot, String action, String notes, List<String> takes) {}
    public record RevisionEdit(String name, Integer paragraph, UUID card, String text) {
        public RevisionEdit {
            require(RevisionText.valid(name, RevisionText.NAME_LIMIT) && RevisionText.valid(text, RevisionText.TEXT_LIMIT)
                    && (paragraph == null || paragraph >= 0) && (paragraph == null) != (card == null));
        }
    }
    public record SourceChoice(ArticlePin article, Integer paragraph, UUID card, Resolution resolution) {
        public SourceChoice { require(article != null && paragraph != null && paragraph >= 0 && card != null && resolution != null); }
    }

    @JsonTypeInfo(use=JsonTypeInfo.Id.NAME, include=JsonTypeInfo.As.EXISTING_PROPERTY, property="domain",visible=true)
    @JsonSubTypes({@JsonSubTypes.Type(value=ArticleDecision.class,name="ARTICLE"),
            @JsonSubTypes.Type(value=BoardDecision.class,name="BOARD")})
    public sealed interface RevisionDecision permits ArticleDecision, BoardDecision {
        Domain domain();
        RevisionPin expected();
        Integer sequence();
        Action action();
        RevisionPin source();
        RevisionEdit edit();
        UUID candidate();
        Integer labels();
        SourceChoice connection();
        @JsonAnySetter default void unknown(String name, Object ignored) { throw new IllegalArgumentException("Unknown decision field"); }
    }
    private static void validate(Domain domain, RevisionPin expected, Integer sequence, Action action,
            RevisionPin source, RevisionEdit edit, UUID candidate, Integer labels, SourceChoice connection) {
        require(expected != null && sequence != null && sequence >= 0 && action != null && action.supports(domain));
        require((source != null) == action.inputs.contains("source") && (edit != null) == action.inputs.contains("edit")
                && (candidate != null) == action.inputs.contains("candidate") && (labels != null) == action.inputs.contains("labels")
                && (connection != null) == action.inputs.contains("connection"));
        if (edit != null) require((domain == Domain.ARTICLE) == (edit.paragraph() != null));
        if (source != null) require(source.assetId().equals(expected.assetId()));
        if (labels != null) require(labels > 0);
    }
    public record ArticleDecision(Domain domain, ArticlePin expected, Integer sequence, Action action,
            ArticlePin source, RevisionEdit edit, UUID candidate, Integer labels, SourceChoice connection) implements RevisionDecision {
        public ArticleDecision {
            require(domain == Domain.ARTICLE);
            validate(domain,expected,sequence,action,source,edit,candidate,labels,connection);
        }
    }
    public record BoardDecision(Domain domain, BoardPin expected, Integer sequence, Action action,
            BoardPin source, RevisionEdit edit, UUID candidate, Integer labels, SourceChoice connection) implements RevisionDecision {
        public BoardDecision {
            require(domain == Domain.BOARD);
            validate(domain,expected,sequence,action,source,edit,candidate,labels,connection);
        }
    }
    public record RevisionRecord(UUID decision, RevisionDecision intent, Pin result) {}
    public record RevisionView(String actor, Domain domain, List<RevisionPoint> history,
            List<RevisionRecord> decisions, int latestLabels, List<String> availableLabels, Pin commonBase) {}
    private static final Family<RevisionRecord> EVENTS = new Family<>("REVISION_DECISION", RevisionRecord.class, true);
    private static final Family<RevisionRecord> RECEIPTS = new Family<>("REVISION_RECEIPT", RevisionRecord.class);
    private final ProjectCreativeVersions store;
    private final IllustratedArticles articles;
    private final StoryboardLibrary boards;
    private final ProjectSources sources;
    private final TimelineProjectAuthorizationService access;
    private final ProjectReadQuery projects;

    public RevisionDesk(ProjectCreativeVersions store, IllustratedArticles articles, StoryboardLibrary boards,
                        ProjectSources sources, TimelineProjectAuthorizationService access, ProjectReadQuery projects) {
        this.store = store;
        this.articles = articles;
        this.boards = boards;
        this.sources = sources;
        this.access = access;
        this.projects = projects;
    }

    private Scope scope(String t, String p) {
        var project = projects.getProject(t, p);
        if (!t.equals(project.tenantId()) || !p.equals(project.id()) || project.workspaceId() == null
                || !"ACTIVE".equals(project.status())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return new Scope(new Tenant(t), new Workspace(project.workspaceId()), new Project(p));
    }

    private static UUID key(Object... parts) {
        return UUID.nameUUIDFromBytes(ReviewedContent.fingerprint(List.of(parts)).getBytes(StandardCharsets.UTF_8));
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException(Problem.INVALID_SELECTION.name());
    }

    private static ResponseStatusException conflict(Problem reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason.name());
    }

    private List<RevisionRecord> events(Scope s, Domain domain, UUID id) {
        var stream = key("decisions.v1", s, domain, id);
        return store.entries(s.tenant().value(), s.project().value(), EVENTS, stream).reversed().stream()
                .map(row -> store.read(s.tenant().value(), s.project().value(), EVENTS, row.pin())).toList();
    }

    private static Pin pin(StoryboardLibrary.Version v) {
        return new Pin(v.boardId(), v.version(), v.contentDigest());
    }

    private static RevisionPoint point(StoryboardLibrary.Version v) {
        var draft = v.draft();
        var shots = draft.cards().stream().map(c -> {
            if (c.shotId() == null) return new ShotNote(c.id(),null,"未分配镜头",c.notes(),List.of());
            var shot = draft.shots().stream().filter(x -> x.shotId().equals(c.shotId())).findFirst().orElseThrow();
            return new ShotNote(c.id(), c.shotId(), shot.action(), c.notes(),
                    draft.alternatives(shot).stream().filter(x -> x.occurrenceId() == null || c.id().equals(x.occurrenceId()))
                            .map(x -> x.label() + " · " + x.source().artifactId() + " [" + x.usable().start()
                                    + ", " + x.usable().end() + ") · " + x.version()).toList());
        }).toList();
        return new RevisionPoint(pin(v), draft.title(), List.of(), shots, null, List.of(), fields(draft));
    }

    // Both document owners enforce contiguous parent ordinals, independent of content equality.
    static <R> Pin common(List<RevisionPoint> points, int selected, Function<Pin,R> ref) {
        var edges = new HashMap<R,List<R>>();
        var pins = new HashMap<R,Pin>();
        for (int i = 0; i < points.size(); i++) {
            var pin = points.get(i).pin();
            if (pin.version() != i + 1) throw new IllegalStateException("Incomplete revision chain");
            pins.put(ref.apply(pin), pin);
            edges.put(ref.apply(pin), i == 0 ? List.of() : List.of(ref.apply(points.get(i - 1).pin())));
        }
        require(selected > 0 && selected <= points.size());
        var bases = new RevisionGraph<R>(edges::get).bestBases(ref.apply(points.getLast().pin()),
                ref.apply(points.get(selected - 1).pin()));
        if (bases.size() != 1) throw new IllegalStateException("Ambiguous parentage");
        return pins.get(bases.iterator().next());
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public RevisionView history(String t, String p, Domain domain, UUID id, int selected) {
        var actor = access.requireRead(t,p).actorId();
        var s = scope(t,p);
        var log = events(s, domain, id);
        if (domain == Domain.BOARD) {
            var points = boards.versions(t,p,id).stream().map(RevisionDesk::point).toList();
            if (points.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            return new RevisionView(actor, domain, points, log, 0, List.of(),
                    common(points, selected, pin -> new BoardRef(s, new BoardId(id), new BoardPin(id,pin.version(),pin.contentDigest()))));
        }
        var points = store.versions(t,p,ProjectCreativeVersions.Kind.ARTICLE,id).reversed().stream().map(entry -> {
            var edition = articles.open(t,p,entry.pin());
            var d = edition.document();
            return new RevisionPoint(entry.pin(), d.title(), d.paragraphs(), List.of(), d.image(), edition.labels(), fields(d));
        }).toList();
        if (points.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var image = points.getLast().image();
        int latest = sources.currentVersion(t,p,image.artifactId(),image.digest());
        return new RevisionView(actor, domain, points, log, latest,
                sources.labelsAt(t,p,image.artifactId(),image.digest(),latest),
                common(points, selected, pin -> new ArticleRef(s, new ArticleId(id), new ArticlePin(id,pin.version(),pin.contentDigest()))));
    }

    private record ReceiptKey(Scope owner, UUID value) {}

    private Optional<RevisionRecord> recorded(ReceiptKey key) {
        String t = key.owner().tenant().value(), p = key.owner().project().value();
        var op = key.value();
        return store.entries(t,p,RECEIPTS,op).stream().findFirst().map(e -> store.read(t,p,RECEIPTS,e.pin()));
    }

    private ReceiptKey operation(String t, String p, Operation key) {
        var actor = access.requireWrite(t,p);
        var owner = scope(t,p);
        return new ReceiptKey(owner,key("decision.v1",owner,actor.actorId(),key));
    }

    public RevisionRecord receipt(String t, String p, Operation key) {
        return recorded(operation(t,p,key)).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record ResolutionTarget(Domain domain, UUID id) {
        public ResolutionTarget { require(domain != null && id != null); }
    }
    public record OperationResolution(boolean closed, RevisionRecord receipt) {
        public OperationResolution { require(closed == (receipt == null)); }
    }
    private static final Family<ResolutionTarget> CLOSED = new Family<>("REVISION_CLOSED",ResolutionTarget.class);

    private Optional<ResolutionTarget> closed(String t,String p,UUID op) {
        return store.entries(t,p,CLOSED,op).stream().findFirst().map(e -> store.read(t,p,CLOSED,e.pin()));
    }

    // An unresolved lookup is never a cancellation. Both writers take the same transaction lock.
    @Transactional
    public OperationResolution resolve(String t,String p,Operation key,ResolutionTarget target) {
        var receipt = operation(t,p,key);
        var op = receipt.value();
        store.lockCreativeCommand(op);
        var prior = recorded(receipt);
        if (prior.isPresent()) {
            var intent = prior.get().intent();
            if (intent.domain() != target.domain() || !intent.expected().assetId().equals(target.id()))
                throw conflict(Problem.OPERATION_REUSED);
            return new OperationResolution(false,prior.get());
        }
        var stopped = closed(t,p,op);
        if (stopped.isEmpty()) {
            if (target.domain() == Domain.ARTICLE
                    ? store.versions(t,p,ProjectCreativeVersions.Kind.ARTICLE,target.id()).isEmpty()
                    : boards.versions(t,p,target.id()).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            store.save(t,p,CLOSED,op,0,"Closed revision operation",target);
        } else if (!stopped.get().equals(target)) throw conflict(Problem.OPERATION_REUSED);
        return new OperationResolution(true,null);
    }

    private void current(String t, String p, ArticlePin article, boolean lock) {
        var pin = article.stored();
        if (lock) store.lockArticleHead(t,p,pin.assetId());
        if (store.versions(t,p,ProjectCreativeVersions.Kind.ARTICLE,pin.assetId()).stream()
                .findFirst().filter(e -> pin.equals(e.pin())).isEmpty()) throw conflict(Problem.STALE_HEAD);
        articles.open(t,p,pin);
    }

    @Transactional
    public RevisionRecord decide(String t, String p, Operation key, RevisionConfirmation confirmation) {
        var command = confirmation.intent();
        var receipt = operation(t,p,key);
        var op = receipt.value();
        store.lockCreativeCommand(op);
        var prior = recorded(receipt);
        if (prior.isPresent()) {
            if (!prior.get().intent().equals(command)) throw conflict(Problem.OPERATION_REUSED);
            return prior.get();
        }
        if (closed(t,p,op).isPresent()) throw conflict(Problem.OPERATION_CLOSED);
        var plan = prepare(t,p,command,true);
        if (!confirmation.binding().equals(plan.preview().binding())) throw conflict(Problem.STALE_DECISION);
        var head = command.expected();
        var id = head.assetId();
        var result = new Pin(id,head.version(),head.contentDigest());
        if (command.action() != Action.PROPOSE && command.action() != Action.REJECT) {
            if (plan.after() instanceof Document doc)
                result = articles.save(t,p,op,new IllustratedArticles.Edit(id,head.version(),doc)).revision();
            else {
                var saved = boards.save(t,p,id,head.version(),(StoryboardDraft) plan.after());
                if (!fields(saved.draft()).equals(plan.preview().after())) throw conflict(Problem.STALE_DECISION);
                result = pin(saved);
            }
        }
        var event = new RevisionRecord(UUID.randomUUID(),command,result);
        var stream = key("decisions.v1",receipt.owner(),command.domain(),id);
        store.save(t,p,EVENTS,stream,command.sequence(),command.action().name(),event);
        store.save(t,p,RECEIPTS,op,0,"Revision receipt",event);
        return event;
    }

    private record Prepared(RevisionPreview preview, Object after) {}

    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public RevisionPreview preview(String t, String p, RevisionDecision command) {
        return prepare(t,p,command,false).preview();
    }

    private Prepared prepare(String t,String p,RevisionDecision command,boolean lock) {
        var actor = access.requireWrite(t,p);
        var s = scope(t,p);
        var head = command.expected();
        var id = head.assetId();
        if (lock && command.action() == Action.LABELS) sources.lockLabelSelection(t,p);
        if (command.connection() != null) current(t,p,command.connection().article(),lock);
        if (command instanceof ArticleDecision article) current(t,p,article.expected(),lock);
        else {
            if (lock) boards.lockHead(t,p,id);
            var versions = boards.versions(t,p,id);
            if (versions.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            if (!pin(versions.getLast()).equals(new Pin(id,head.version(),head.contentDigest()))) throw conflict(Problem.STALE_HEAD);
        }
        var log = events(s,command.domain(),id);
        if (log.size() != command.sequence()) throw conflict(Problem.STALE_DECISION);
        var proposal = command;
        if (command.candidate() != null) {
            if (log.stream().anyMatch(e -> command.candidate().equals(e.intent().candidate())))
                throw conflict(Problem.STALE_DECISION);
            proposal = log.stream().filter(e -> command.candidate().equals(e.decision()))
                    .map(RevisionRecord::intent).filter(i -> i.action() == Action.PROPOSE).findFirst()
                    .orElseThrow(() -> conflict(Problem.STALE_DECISION));
        }
        Object before, after;
        Pin source;
        boolean reject = command.action() == Action.REJECT;
        if (command instanceof ArticleDecision a && proposal instanceof ArticleDecision edit) {
            var selected = edit.source() == null ? a.expected() : edit.source();
            source = selected.stored();
            before = articles.open(t,p,a.expected().stored()).document();
            after = reject ? before : article(new ArticleRef(s,new ArticleId(id),selected),edit);
        } else if (command instanceof BoardDecision b && proposal instanceof BoardDecision edit) {
            var selected = edit.source() == null ? b.expected() : edit.source();
            source = new Pin(id,selected.version(),selected.contentDigest());
            before = boards.read(t,p,id,head.version()).draft();
            after = reject ? before : board(new BoardRef(s,new BoardId(id),selected),edit);
        } else throw conflict(Problem.INVALID_SELECTION);
        var binding = ReviewedContent.fingerprint(List.of(s,actor.actorId(),command,proposal,source,before,after));
        return new Prepared(new RevisionPreview(binding,source,fields(before),fields(after)),after);
    }

    private Document article(ArticleRef ref, ArticleDecision plan) {
        var s = ref.scope();
        var edition = articles.open(s.tenant().value(),s.project().value(),ref.pin().stored());
        var d = edition.document();
        var lines = new ArrayList<>(d.paragraphs());
        if (plan.edit() != null) {
            int index = index(plan.edit().paragraph(),lines.size());
            lines.set(index,plan.edit().text());
        }
        var image = d.image();
        if (plan.labels() != null) {
            if (edition.currentLabelVersion() != plan.labels() || plan.labels() <= image.labelVersion())
                throw conflict(Problem.STALE_DECISION);
            image = new IllustratedArticles.Image(image.artifactId(),image.digest(),plan.labels());
        }
        return new Document(d.title(),lines,image);
    }

    private static int index(Integer n,int size) {
        require(n != null && n >= 0 && n < size);
        return n;
    }

    private StoryboardDraft board(BoardRef ref, BoardDecision plan) {
        var s = ref.scope();
        var v = boards.read(s.tenant().value(),s.project().value(),ref.board().value(),ref.pin().version());
        require(v.contentDigest().equals(ref.pin().contentDigest()));
        var d = v.draft();
        if (plan.action() == Action.RESTORE) return d;
        var link = plan.connection();
        var card = link == null ? plan.edit().card() : link.card();
        var cards = new ArrayList<>(d.cards());
        var old = new Occurrence(ref,card).find(d);
        String text;
        if (link == null) text = plan.edit().text();
        else {
            var lines = articles.open(s.tenant().value(),s.project().value(),link.article().stored()).document().paragraphs();
            var incoming = lines.get(index(link.paragraph(),lines.size()));
            text = link.resolution() == Resolution.REPLACE ? incoming : old.notes() + "\n" + incoming;
        }
        cards.set(cards.indexOf(old),new StoryboardDraft.Card(old.id(),old.sceneId(),old.shotId(),text,
                old.plannedDuration(),old.reference(),old.environmentId(),old.panels(),old.referenceProduction()));
        return new StoryboardDraft(d.title(),d.script(),d.scenes(),d.shots(),d.candidates(),cards,d.environments());
    }
}
