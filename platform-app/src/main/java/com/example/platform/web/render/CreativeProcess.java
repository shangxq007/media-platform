package com.example.platform.web.render;

import com.example.platform.workflow.run.*;
import com.example.platform.workflow.plan.*;
import com.example.platform.operation.application.CreativeRecipeDefinition.Binding;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.example.platform.workflow.run.RunJson.*;
import static com.example.platform.web.render.WorkflowEvidence.input;

@Service
@Transactional
public class CreativeProcess {
    private final WorkflowPackages packages;
    private final WorkflowRunService runs;
    private final WorkflowRunStore store;
    private final CreativeWorkflowCatalog catalog;
    private final SourceInterest marks;
    private final CreativeProposalService proposals;
    private final StoryboardLibrary boards;
    private final StoryboardUses uses;
    private final TimelineProjectAuthorizationService access;

    public CreativeProcess(WorkflowPackages packages, WorkflowRunService runs, WorkflowRunStore store, CreativeWorkflowCatalog catalog,
            SourceInterest marks, CreativeProposalService proposals, StoryboardLibrary boards,
            StoryboardUses uses, TimelineProjectAuthorizationService access) {
        this.packages=packages; this.runs=runs; this.store=store; this.catalog=catalog; this.marks=marks; this.proposals=proposals;
        this.boards=boards; this.uses=uses; this.access=access;
    }

    public enum Repeat { ALL, KEEP_MARK, KEEP_TARGET, KEEP_BOTH }
    public record Recipe(String recipeId, int version, String contentDigest) {}
    public record Shot(StoryboardLibrary.Pin board, UUID occurrenceId, UUID candidateId, String candidateVersion) {}
    public record Intent(UUID key, String definitionId, int version, String planDigest, String revisionId, String contentHash,
            ProjectCreativeVersions.Pin mark, String clipId, Recipe recipe, Shot shot, String title,
            String origin, Repeat repeat, int maxCalls, int maxCharge) {
        public Intent {
            if (key==null || definitionId==null || version<1 || planDigest==null || revisionId==null || contentHash==null
                    || mark==null || clipId==null || (recipe==null)==(shot==null) || title==null || title.isBlank()
                    || title.length()>100 || repeat==null || (repeat!=Repeat.ALL && origin==null)
                    || maxCalls!=0 || maxCharge!=0)
                throw new IllegalArgumentException("Choose exact local inputs, no paid or outbound calls");
        }
    }
    public record Option(Shot shot, ProjectCreativeVersions.Pin mark, String label, String clipId) {}
    public record Options(CreativeProposalService.Discovery context, List<SourceInterest.Match> marks, List<Option> shots) {}
    public record Impact(String boundDigest, Map<String,String> steps, CreativeProposalDraft preview, String decision) {}
    private record Prepared(Impact impact, String inputs) {}
    public record Transfer(UUID proposalId, int version, String contentDigest, String run, String stepDigest) {}
    public record Detail(CreativeWorkflowCatalog.Handoff handoff, CreativeWorkflowCatalog.Snapshot snapshot,
                         Intent intent, Map<String,Object> evidence, Map<String,Object> target, Transfer transfer) {}

    public Options options(String t, String p) {
        var context=proposals.discover(t,p);
        var placements=uses.at(t,p,context.revisionId());
        var result=new ArrayList<Option>();
        for(var b:boards.list(t,p)) {
            if (b.archived()) continue;
            var board=boards.read(t,p,b.boardId(),b.currentVersion());
            var pin=new StoryboardLibrary.Pin(b.boardId(),board.version(),board.contentDigest(),StoryboardLibrary.SelectionMode.CURRENT);
            for(var c:board.draft().candidates()) {
                if(c.occurrenceId()==null || c.sourceMark()==null) continue;
                for(var u:placements) if(u.board().boardId().equals(b.boardId()) && u.occurrenceId().equals(c.occurrenceId()))
                    result.add(new Option(new Shot(pin,c.occurrenceId(),c.id(),c.version()),c.sourceMark(),b.title()+" / "+c.label(),u.clipId()));
            }
        }
        return new Options(context,marks.search(t,p,""),result);
    }

    private CreativeProposalDraft target(String t,String p,Intent i,SourceInterest.Mark mark) {
        var context=proposals.discover(t,p);
        if (!context.revisionId().equals(i.revisionId()) || !context.contentHash().equals(i.contentHash()))
            throw new IllegalArgumentException("Refresh the timeline head and review placement again");
        var target=context.targets().stream().filter(x -> x.placement().clipId().equals(i.clipId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown placement"));
        var b=target.placement();
        if (i.recipe()!=null) {
            var r=i.recipe();
            var def=context.recipes().stream().filter(v -> !v.archived() && v.recipeId().equals(r.recipeId())
                    && v.version()==r.version() && v.contentDigest().equals(r.contentDigest())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Recipe no longer available"));
            var slots=def.definition().slots();
            if(slots.size()!=1 || !b.artifactId().equals(mark.source().artifactId()) || !b.streamId().equals(mark.source().streamId())
                    || !b.contentDigest().equals(mark.source().contentDigest()))
                throw new IllegalArgumentException("Use one recipe slot on the marked original stream");
            var use=new CreativeProposalDraft.RecipeUse(r.recipeId(),r.version(),r.contentDigest(),
                    List.of(new Binding(slots.getFirst().name(),b.clipId(),b.artifactId(),b.contentDigest(),b.streamId())));
            return new CreativeProposalDraft(i.title(),"main",i.revisionId(),i.contentHash(),use,null,List.of());
        }
        var s=i.shot();
        if (s.board()==null || s.board().mode()!=StoryboardLibrary.SelectionMode.CURRENT)
            throw new IllegalArgumentException("Current board pin required");
        var board=boards.forAdoption(t,p,s.board(),false);
        var candidate=board.draft().candidates().stream().filter(c->c.id().equals(s.candidateId())
                && c.version().equals(s.candidateVersion()) && c.occurrenceId()!=null && c.occurrenceId().equals(s.occurrenceId())
                && i.mark().equals(c.sourceMark())).findFirst().orElseThrow(()->new IllegalArgumentException("Check candidate, mark and occurrence"));
        var use=uses.at(t,p,i.revisionId()).stream().filter(u->u.clipId().equals(i.clipId()) && u.occurrenceId().equals(s.occurrenceId())
                && u.board().boardId().equals(s.board().boardId())).findFirst()
                .orElseThrow(()->new IllegalArgumentException("Wrong placement for occurrence"));
        var choice=new StoryboardAdoption.Choice(s.occurrenceId(),candidate.id(),candidate.version(),candidate.usable(),null,b);
        var adoption=new StoryboardAdoption(s.board(),use.trackId(),target.start(),null,List.of(choice),
                board.draft().cards().stream().map(c->c.id()).filter(id->!id.equals(s.occurrenceId())).toList());
        return new CreativeProposalDraft(i.title(),"main",i.revisionId(),i.contentHash(),null,null,List.of(),adoption);
    }

    private Prepared prepare(String t,String p,Intent i) {
        var snapshot=catalog.read(t,p,i.definitionId(),i.version());
        if (!snapshot.editableProfile() || !"PUBLISHED".equals(snapshot.definition().status()) || !snapshot.planDigest().equals(i.planDigest()))
            throw new IllegalArgumentException("Choose an exact published creative version");
        var m=marks.current(t,p,i.mark());
        var proposal=target(t,p,i,m);
        proposals.checkDraft(t,p,proposal,i.key());
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)read(write(proposal),JsonNode.class);
        body.remove("title");
        var data=new TreeMap<String,Object>();
        data.put("mark",Map.of("decision",m.decision(),"pin",i.mark(),"mark",m));
        var target=new TreeMap<String,Object>(Map.of("body",body,"sound","PRESERVE_INDEPENDENT","clipId",i.clipId()));
        packages.check(t,p,i).ifPresent(instance -> {
            target.put("font",instance.font());
            target.put("template",instance.file().pin());
            target.put("instance",instance.instanceId());
        });
        data.put("target",target);
        data.put("title",i.title());
        var inputs=RunJson.inputs(write(data));
        var reuse=new TreeMap<String,Object>();
        var impact=new TreeMap<String,String>();
        var origin=i.origin()==null?null:catalog.status(t,p,i.origin());
        for(var node:snapshot.definition().nodes()){
            var id=node.nodeId();
            boolean evidence=node.nodeType().equals("READ_MARK");
            if(!evidence && !node.nodeType().equals("READ_TARGET")){
                impact.put(id,"Evaluate selected path anew"); continue;
            }
            var field=evidence?"mark":"target";
            if(origin==null || i.repeat()==Repeat.ALL || i.repeat()==(evidence?Repeat.KEEP_TARGET:Repeat.KEEP_MARK)){
                impact.put(id,"Execute by selection"); continue;
            }
            if(!origin.run().workflowPlanDigest().equals(i.planDigest()) || !"SUCCEEDED".equals(origin.run().status())){
                impact.put(id,"Origin plan or completion differs"); continue;
            }
            var row=origin.run().steps().stream().filter(x -> x.get("step_id").toString().startsWith(id+":")
                    && "COMPLETED".equals(x.get("status"))).findFirst().orElseThrow();
            var result=read((String)row.get("result_json"),CreativeResults.Result.class);
            if(!result.intact() || !result.action().equals(node.nodeType())) throw new IllegalArgumentException("Origin integrity failed");
            if(!result.value().equals(read(inputs.get(field),JsonNode.class))){
                impact.put(id,"Dependency changed"); continue;
            }
            reuse.put(id,Map.of("run",i.origin(),"value",result.value(),"digest",result.digest()));
            impact.put(id,"Reuse exact authorized result from "+i.origin());
        }
        var bound=digest(write(List.of(i.planDigest(),inputs)));
        data.put("intent",i); data.put("reuse",reuse);
        return new Prepared(new Impact(bound,impact,m.decision()==SourceInterest.Decision.INTEREST?proposal:null,m.decision().name()),write(data));
    }

    public Impact impact(String t,String p,Intent i){return prepare(t,p,i).impact();}
    public WorkflowRunService.View receipt(String t,String p,Intent i){
        access.requireRead(t,p);
        var accepted=runs.recover(t,p,i.key().toString(),RunJson.inputs(write(Map.of("intent",i))).get("intent"))
                .orElseThrow(CreativeWorkflowCatalog::unavailable);
        catalog.status(t,p,accepted.id());
        return accepted;
    }

    public WorkflowRunService.View start(String t,String p,Intent i){
        access.requireRead(t,p);
        var prior=runs.recover(t,p,i.key().toString(),RunJson.inputs(write(Map.of("intent",i))).get("intent"));
        if(prior.isPresent())return prior.get();
        var prepared=prepare(t,p,i);
        return runs.startCreative(t,new WorkflowRunService.Start(i.definitionId(),i.version(),p,i.key().toString(),prepared.inputs()));
    }

    private Transfer transfer(String id){
        return store.receipt(id,"@proposal").stream().findFirst().map(r->read((String)r.get("result_json"),Transfer.class)).orElse(null);
    }

    private static Map<String,Object> fields(WorkflowRunStore.Run run,String name) {
        return RunJson.MAPPER.convertValue(input(run,name),new com.fasterxml.jackson.core.type.TypeReference<>() {});
    }

    public Detail detail(String t,String p,String id){
        var h=catalog.status(t,p,id);
        var run=store.require(id);
        var snapshot=catalog.read(t,p,h.definitionId(),h.version());
        if(!snapshot.planDigest().equals(run.workflowPlanDigest()))throw new IllegalStateException("Pinned plan mismatch");
        return new Detail(h,snapshot,read(input(run,"intent").toString(),Intent.class),fields(run,"mark"),fields(run,"target"),transfer(id));
    }

    public Transfer handoff(String t,String p,String id){
        access.requireWrite(t,p);
        var detail=detail(t,p,id);
        var run=store.lock(id);
        if(!"SUCCEEDED".equals(run.status())||run.cancelRequested())throw new IllegalArgumentException("Successful run required");
        var prior=transfer(id);
        if(prior!=null)return prior;
        var result=detail.handoff().run().steps().stream().filter(x->x.get("result_json")!=null)
                .map(x->read((String)x.get("result_json"),CreativeResults.Result.class))
                .filter(x->x.action().equals("PREPARE_PROPOSAL") && x.intact()).findFirst()
                .orElseThrow(()->new IllegalArgumentException("No approved proposal"));
        var i=detail.intent();
        packages.check(t,p,i);
        var expected=target(t,p,i,marks.current(t,p,i.mark()));
        var draft=read(result.value().required("draft").toString(),CreativeProposalDraft.class);
        if(!expected.equals(draft))throw new IllegalArgumentException("Changed proposal binding");
        var saved=proposals.save(t,p,null,0,CreativeProposalDraft.Origin.MANUAL,draft);
        var receipt=new Transfer(saved.proposalId(),saved.version(),saved.contentDigest(),id,result.digest());
        store.receipt(id,"@proposal",result.digest(),write(receipt));
        return receipt;
    }
}
