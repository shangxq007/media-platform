package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.IllustratedArticles.Document;
import com.example.platform.creative.ProjectCreativeVersions.Family;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.RevisionGraph;
import java.nio.charset.StandardCharsets;
import java.util.*;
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
    public enum Action { PROPOSE, REJECT, ADOPT, RESTORE, LABELS, CONNECT }
    public enum Resolution { KEEP_AND_APPEND, REPLACE }
    public enum Problem { STALE_HEAD, STALE_DECISION, OPERATION_REUSED, INVALID_SELECTION }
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
    record ArticleRef(Scope scope, ArticleId article, Pin pin) {
        ArticleRef { require(article.value().equals(pin.assetId())); }
    }
    record BoardRef(Scope scope, BoardId board, Pin pin) {
        BoardRef { require(board.value().equals(pin.assetId())); }
    }
    public record Operation(UUID value) { public Operation { Objects.requireNonNull(value); } }
    public record RevisionPoint(Pin pin, String title, List<String> paragraphs, List<ShotNote> shots,
                                IllustratedArticles.Image image, List<String> labels, List<ReviewField> fields) {}
    public record ShotNote(UUID card, String shot, String action, String notes, List<String> takes) {}
    public record RevisionEdit(String name, Integer paragraph, UUID card, String text) {
        public RevisionEdit {
            require(name != null && !name.isBlank() && name.length() <= 80 && text != null
                    && !text.isBlank() && text.length() <= 4000 && (paragraph == null) != (card == null));
        }
    }
    public record SourceChoice(Pin article, int paragraph, UUID card, Resolution resolution) {}
    public record RevisionDecision(Domain domain, Pin expected, int sequence, Action action,
            Pin source, RevisionEdit edit, UUID candidate, Integer labels, SourceChoice connection) {
        public RevisionDecision {
            require(domain != null && expected != null && sequence >= 0 && action != null);
            require((source != null) == (action == Action.PROPOSE || action == Action.RESTORE)
                    && (edit != null) == (action == Action.PROPOSE)
                    && (candidate != null) == (action == Action.REJECT || action == Action.ADOPT)
                    && (labels != null) == (action == Action.LABELS && domain == Domain.ARTICLE)
                    && (connection != null) == (action == Action.CONNECT && domain == Domain.BOARD));
            if (edit != null) require((domain == Domain.ARTICLE) == (edit.paragraph() != null));
            if (source != null) require(source.assetId().equals(expected.assetId()));
            if (action == Action.LABELS) require(labels != null);
            if (action == Action.CONNECT) require(connection != null && connection.article() != null
                    && connection.resolution() != null && connection.card() != null);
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
                    common(points, selected, pin -> new BoardRef(s, new BoardId(id), pin)));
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
                common(points, selected, pin -> new ArticleRef(s, new ArticleId(id), pin)));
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

    private void current(String t, String p, Pin pin, boolean lock) {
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
        var plan = prepare(t,p,command,true);
        if (!confirmation.binding().equals(plan.preview().binding())) throw conflict(Problem.STALE_DECISION);
        var head = command.expected();
        var id = head.assetId();
        var result = head;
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
        if (command.domain() == Domain.ARTICLE) current(t,p,head,lock);
        else {
            if (lock) boards.lockHead(t,p,id);
            var versions = boards.versions(t,p,id);
            if (versions.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            if (!pin(versions.getLast()).equals(head)) throw conflict(Problem.STALE_HEAD);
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
        var source = proposal.source() == null ? head : proposal.source();
        Object before, after;
        boolean reject = command.action() == Action.REJECT;
        if (command.domain() == Domain.ARTICLE) {
            before = articles.open(t,p,head).document();
            after = reject ? before : article(new ArticleRef(s,new ArticleId(id),source),proposal);
        } else {
            before = boards.read(t,p,id,head.version()).draft();
            after = reject ? before : board(new BoardRef(s,new BoardId(id),source),proposal);
        }
        var binding = ReviewedContent.fingerprint(List.of(s,actor.actorId(),command,proposal,source,before,after));
        return new Prepared(new RevisionPreview(binding,source,fields(before),fields(after)),after);
    }

    private Document article(ArticleRef ref, RevisionDecision plan) {
        var s = ref.scope();
        var edition = articles.open(s.tenant().value(),s.project().value(),ref.pin());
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

    private StoryboardDraft board(BoardRef ref, RevisionDecision plan) {
        var s = ref.scope();
        var v = boards.read(s.tenant().value(),s.project().value(),ref.board().value(),ref.pin().version());
        require(pin(v).equals(ref.pin()));
        var d = v.draft();
        if (plan.action() == Action.RESTORE) return d;
        var link = plan.connection();
        var card = link == null ? plan.edit().card() : link.card();
        var cards = new ArrayList<>(d.cards());
        var old = new Occurrence(ref,card).find(d);
        String text;
        if (link == null) text = plan.edit().text();
        else {
            var lines = articles.open(s.tenant().value(),s.project().value(),link.article()).document().paragraphs();
            var incoming = lines.get(index(link.paragraph(),lines.size()));
            text = link.resolution() == Resolution.REPLACE ? incoming : old.notes() + "\n" + incoming;
        }
        cards.set(cards.indexOf(old),new StoryboardDraft.Card(old.id(),old.sceneId(),old.shotId(),text,
                old.plannedDuration(),old.reference(),old.environmentId(),old.panels(),old.referenceProduction()));
        return new StoryboardDraft(d.title(),d.script(),d.scenes(),d.shots(),d.candidates(),cards,d.environments());
    }
}
