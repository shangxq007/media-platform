package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.prompt.StagePromptPreview;
import com.example.platform.security.TimelineProjectAuthorizationService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.creative.ProjectCreativeVersions.Kind.SOURCE_MARK;
import static com.example.platform.creative.BriefRecords.*;

/** The typed walk reads one versioned brief into two named observations. Decisions append
 * independently and commit in the same transaction as the respective domain revision. */
@Service
@Transactional
public class BriefWorkflow {
    public enum Output { ARTICLE, BOARD }
    public enum Verdict { ACCEPT, REJECT }
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorStage")
    public record Stage(String name, String templateId, String version, String style) {
        public Stage {
            check(name,80); check(templateId,128); check(version,100); check(style,80);
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorBriefTemplate")
    public record BriefTemplate(String definitionId,int version, String planDigest,Stage article,Stage board) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorPublication")
    public record Publication(Pin pin, BriefTemplate template) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorAssignment")
    public record Assignment(UUID key, Pin publication, String title, List<String> facts, IllustratedArticles.Image image, Pin source) {
        public Assignment {
            check(title,100);
            if (publication==null || key==null || image==null || source==null || facts==null || facts.size()<2 || facts.size()>8)
                throw new IllegalArgumentException("Choose a template, image, video mark and two to eight ordered facts");
            facts.forEach(f -> check(f,180));
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorBriefRun")
    public record BriefRun(Assignment assignment,String actor,Pin brief,String runId) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorDraft")
    public record Draft(String title,List<String> lines,String styleOverride,Integer refreshLabels) {
        public Draft {
            IllustratedArticles.Document.validateText(title,lines);
            lines=List.copyOf(lines);
            if(styleOverride!=null)check(styleOverride,80);
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorSelection")
    public record Selection(UUID key,Output output,int prior,Draft draft,Boolean reset,Integer head,IllustratedArticles.Image refreshFrom) {
        public Selection {
            if(output==Output.BOARD && draft!=null){
                check(draft.title(),100);
                if(draft.lines().size()<2||draft.lines().size()>8)throw new IllegalArgumentException("Keep two to eight shots");
                draft.lines().forEach(f->check(f,400));
            }
            if(key==null||output==null||prior<0)throw new IllegalArgumentException("Select a branch and current attempt");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorProposal")
    public record Proposal(Draft original,Draft edited,Stage stage,String resolved,String digest,
                           int acceptedVersion,int head,IllustratedArticles.Image image,IllustratedArticles.Image target,
                           Draft accepted,int availableLabels) {}
    private record Basis(Draft accepted,Draft current,int version,int head,String identity,IllustratedArticles.Image image) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorDecisionRecovery")
    public record Recovery(String actor,Choice choice,Decision receipt) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorChoice")
    public record Choice(Selection selection,UUID operation,String digest,Verdict verdict) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorDecision")
    public record Decision(Choice choice,String actor,IllustratedArticles.Receipt article,StoryboardLibrary.Pin board) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CreatorOverview")
    public record Overview(BriefRun run,String status,List<Decision> articles,List<Decision> boards,boolean sourceAdvanced,int currentLabels,Integer acceptedLabels,boolean videoAdvanced,
                           IllustratedArticles.Image acceptedImage,IllustratedArticles.Image currentImage,
                           int originalAvailable,int acceptedAvailable) {}

    private final TimelineProjectAuthorizationService access;
    private final ProjectCreativeVersions assets;
    private final BriefRecords versions;
    private final CreativeWorkflowCatalog catalog;
    private final CreativeProcess process;
    private final StagePromptPreview prompts;
    private final SourceInterest marks;
    private final IllustratedArticles articles;
    private final StoryboardLibrary boards;
    private final ProjectSources sources;

    public BriefWorkflow(TimelineProjectAuthorizationService access,ProjectCreativeVersions assets,BriefRecords versions,
                         CreativeWorkflowCatalog catalog, CreativeProcess process, StagePromptPreview prompts,
                         SourceInterest marks, IllustratedArticles articles, StoryboardLibrary boards, ProjectSources sources) {
        this.assets=assets; this.access=access; this.versions=versions; this.catalog=catalog; this.process=process;
        this.prompts=prompts; this.marks=marks; this.articles=articles; this.boards=boards; this.sources=sources;
    }

    private static void check(String text,int max) {
        if(text==null||text.isBlank()||text.length()>max) throw new IllegalArgumentException("Enter bounded nonempty values");
    }
    private static void require(boolean ok) {
        if(!ok)throw new ResponseStatusException(HttpStatus.CONFLICT,"Inputs or decision changed. Reopen the pinned brief and review.");
    }
    private static UUID id(String prefix,Object value) {
        return UUID.nameUUIDFromBytes((prefix+":"+value).getBytes(StandardCharsets.UTF_8));
    }
    private static String digest(Object value){return CreativeRecipeDefinition.digest(value);}

    public Publication publish(String t,String p,BriefTemplate input) {
        catalog.requireLayoutEdit(t,p,input.definitionId());
        var snap=catalog.read(t,p,input.definitionId(),input.version());
        require("PUBLISHED".equals(snap.definition().status()) && snap.editableProfile()
                && snap.planDigest().equals(input.planDigest()) && snap.ports().usesTypedPorts()
                && snap.ports().nodes().stream().filter(n->"RETURN_MARK".equals(n.nodeType())).count()==2
                && input.article()!=null && input.board()!=null && !input.article().name().equals(input.board().name())
                && !input.article().templateId().equals(input.board().templateId()));
        for(Stage stage:List.of(input.article(),input.board()))
            prompts.preview(stage.templateId(),stage.version(),Map.of("title","Preview","facts","Preview","style",stage.style()));
        var key=id("publication",digest(input));
        var saved=versions.entries(t,p,BRIEF_TEMPLATE,key);
        var pin=saved.isEmpty()?versions.save(t,p,BRIEF_TEMPLATE,key,0,snap.definition().name(),input):saved.getFirst().pin();
        return new Publication(pin,input);
    }
    public List<Publication> templates(String t,String p) {
        return versions.entries(t,p,BRIEF_TEMPLATE,null).stream().map(e->{
            var input=versions.read(t,p,BRIEF_TEMPLATE,e.pin());
            catalog.requireDefinitionRead(t,p,input.definitionId());
            return new Publication(e.pin(),input);
        }).toList();
    }
    public BriefRun start(String t,String p,Assignment input) {
        var actor=access.requireWrite(t,p).actorId();
        marks.lockForReview(t,p);
        var prior=versions.entries(t,p,BRIEF_RUN,input.key());
        if(!prior.isEmpty()){
            var run=versions.read(t,p,BRIEF_RUN,prior.getFirst().pin());
            require(run.actor().equals(actor)&&run.assignment().equals(input));
            process.detail(t,p,run.runId());
            return run;
        }
        var template=versions.read(t,p,BRIEF_TEMPLATE,input.publication());
        var video=marks.current(t,p,input.source());
        require(video.decision()==SourceInterest.Decision.INTEREST);
        articles.requireImage(t,p,input.image());
        require(input.image().labelVersion()==sources.currentVersion(t,p,input.image().artifactId(),input.image().digest()));
        var brief=marks.save(t,p,id("brief",input.key()),null,new SourceInterest.Mark(video.source(),video.start(),video.end(),
                video.decision(),input.title(),String.join("\n",input.facts())+"\nSource "+digest(input)));
        var intent=new CreativeProcess.Intent(input.key(),template.definitionId(),template.version(),template.planDigest(),
                null,null,null,null,null,null,null,null,CreativeProcess.Repeat.ALL,0,0,Map.of("briefSource",brief));
        var run=new BriefRun(input,actor,brief,process.start(t,p,intent).id());
        versions.save(t,p,BRIEF_RUN,input.key(),0,input.title(),run);
        return run;
    }
    public List<ProjectCreativeVersions.Entry> runs(String t,String p) {
        catalog.requireDefinitionRead(t,p);
        return versions.entries(t,p,BRIEF_RUN,null);
    }
    private List<Decision> decisions(String t,String p,UUID key,Output output){
        return versions.entries(t,p,BRIEF_DECISION,id(output.name(),key)).stream()
                .sorted(Comparator.comparingInt(e->e.pin().version()))
                .map(e->versions.read(t,p,BRIEF_DECISION,e.pin())).toList();
    }
    public Overview open(String t,String p,UUID key){
        var pin=versions.entries(t,p,BRIEF_RUN,key).stream().findFirst().orElseThrow(CreativeWorkflowCatalog::unavailable).pin();
        var run=versions.read(t,p,BRIEF_RUN,pin);
        var detail=process.detail(t,p,run.runId());
        require(detail.intent().sources().equals(Map.of("briefSource",run.brief())));
        var a=run.assignment();
        var videoAdvanced=assets.heads(t,p,SOURCE_MARK).stream().noneMatch(e->e.pin().equals(a.source()));
        var articleHistory=decisions(t,p,key,Output.ARTICLE);
        var effective=accepted(articleHistory).map(d->assets.read(t,p,ProjectCreativeVersions.Kind.ARTICLE,
                d.article().revision(),IllustratedArticles.Document.class).image()).orElse(a.image());
        var head=accepted(articleHistory).map(d->articleHead(t,p,d.article().revision()))
                .map(pin0->assets.read(t,p,ProjectCreativeVersions.Kind.ARTICLE,pin0,IllustratedArticles.Document.class).image())
                .orElse(a.image());
        var current=available(t,p,head);
        return new Overview(run,detail.handoff().run().status(),articleHistory,decisions(t,p,key,Output.BOARD),
                videoAdvanced || current!=head.labelVersion(),current,effective.labelVersion(),videoAdvanced,
                effective,head,available(t,p,a.image()),available(t,p,effective));
    }
    private Pin articleHead(String t,String p,Pin prior){
        return assets.versions(t,p,ProjectCreativeVersions.Kind.ARTICLE,prior.assetId()).getFirst().pin();
    }
    private int available(String t,String p,IllustratedArticles.Image image){
        return sources.currentVersion(t,p,image.artifactId(),image.digest());
    }
    private static List<Decision> history(Overview view,Output output){
        return output==Output.ARTICLE?view.articles():view.boards();
    }
    static Optional<Decision> accepted(List<Decision> past) {
        return past.reversed().stream().filter(d -> d.choice().verdict()==Verdict.ACCEPT).findFirst();
    }

    static Draft continueArticle(IllustratedArticles.Document doc,Draft accepted) {
        // The saved image already includes the previous refresh. Do not replay that command.
        return new Draft(doc.title(),doc.paragraphs(),accepted.styleOverride(),null);
    }

    private Basis basis(String t,String p,Selection s,Overview view,Draft original) {
        var input=view.run().assignment();
        var prior=accepted(history(view,s.output()));
        if(prior.isEmpty())return new Basis(original,original,0,0,"initial",input.image());
        var decision=prior.get();
        var edit=decision.choice().selection().draft();
        if(s.output()==Output.ARTICLE){
            var pin=decision.article().revision();
            var head=articleHead(t,p,pin);
            var doc=articles.open(t,p,head).document();
            var current=continueArticle(doc,edit);
            return new Basis(edit,current,pin.version(),head.version(),head.contentDigest(),doc.image());
        }
        var board=decision.board();
        var latest=boards.versions(t,p,board.boardId()).getLast();
        var current=edit;
        if(latest.version()!=board.version()){
            // Only round-trip the brief profile. Never flatten an independent shot plan.
            var draft=latest.draft();
            current=new Draft(draft.title(),draft.shots().stream().map(StoryboardDraft.Intent::action).toList(),
                    draft.shots().getFirst().motion(),null);
        }
        return new Basis(edit,current,board.version(),latest.version(),latest.contentDigest(),input.image());
    }

    public Proposal preview(String t,String p,Selection selection) {
        return preview(t,p,selection,open(t,p,selection.key()));
    }
    private Proposal preview(String t,String p,Selection selection,Overview view){
        require("SUCCEEDED".equals(view.status()) && history(view,selection.output()).size()==selection.prior());
        var input=view.run().assignment();
        var template=versions.read(t,p,BRIEF_TEMPLATE,input.publication());
        var stage=selection.output()==Output.ARTICLE?template.article():template.board();
        var initial=new Draft(input.title(),input.facts(),null,null);
        var base=basis(t,p,selection,view,initial);
        boolean reset=Boolean.TRUE.equals(selection.reset());
        var edit=selection.draft()==null?(reset?initial:base.current()):selection.draft();
        var image=reset?input.image():base.image();
        int available=selection.output()==Output.ARTICLE?available(t,p,image):0;
        if(edit.refreshLabels()==null)require(selection.refreshFrom()==null);
        if(selection.output()==Output.ARTICLE){
            if(edit.refreshLabels()!=null){
                require(image.equals(selection.refreshFrom()) && edit.refreshLabels()==available && available>image.labelVersion());
                image=new IllustratedArticles.Image(image.artifactId(),image.digest(),edit.refreshLabels());
            }
            articles.requireImage(t,p,image);
            sources.labelsAt(t,p,image.artifactId(),image.digest(),image.labelVersion());
        }else{
            require(edit.refreshLabels()==null && edit.lines().size()==input.facts().size());
            if(base.head()!=base.version()){
                var pin=accepted(view.boards()).orElseThrow().board();
                var current=boards.read(t,p,pin.boardId(),base.head()).draft();
                if(!current.equals(storyboard(selection.key(),marks.current(t,p,view.run().brief()),base.current(),stage)))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"The shot plan has independent changes. Open the storyboard to preserve its sources.");
            }
        }
        var style=edit.styleOverride()==null?stage.style():edit.styleOverride();
        var rendered=prompts.preview(stage.templateId(),stage.version(),
                Map.of("title",edit.title(),"facts",String.join("\n",edit.lines()),"style",style));
        var hash=digest(List.of(t,p,access.requireWrite(t,p).actorId(),view.run(),selection.output(),selection.prior(),
                base,reset,image,stage,edit,rendered));
        return new Proposal(base.current(),edit,stage,rendered,hash,base.version(),base.head(),base.image(),image,base.accepted(),available);
    }

    private UUID operation(String actor,UUID key){return id("decision",List.of(actor,key));}

    // Only the opaque operation id goes into the tab. Reviewed payloads stay under project authorization.
    public Recovery recover(String t,String p,UUID key,Output output,UUID operation) {
        var actor=access.requireWrite(t,p).actorId();
        var view=open(t,p,key);
        if(operation==null)return new Recovery(actor,null,null);
        var entries=versions.entries(t,p,BRIEF_REVIEW,id("review",operation(actor,operation)));
        if(entries.isEmpty())throw CreativeWorkflowCatalog.unavailable();
        var choice=versions.read(t,p,BRIEF_REVIEW,entries.getFirst().pin());
        require(choice.selection().key().equals(key) && choice.selection().output()==output);
        var receipt=history(view,output).stream().filter(d->d.actor().equals(actor)&&d.choice().equals(choice)).findFirst();
        return new Recovery(actor,choice,receipt.orElse(null));
    }

    public Decision decide(String t,String p,Choice choice){return submit(t,p,choice,false);}
    public void prepare(String t,String p,Choice choice){submit(t,p,choice,true);}

    private Decision submit(String t,String p,Choice choice,boolean prepare){
        var actor=access.requireWrite(t,p).actorId();
        if(choice==null||choice.operation()==null||choice.selection()==null||choice.verdict()==null||choice.selection().draft()==null)
            throw new IllegalArgumentException("Review an explicit draft and decision");
        var s=choice.selection();
        var op=operation(actor,choice.operation());
        assets.lockArticleCommand(op);
        var view=open(t,p,s.key());
        var past=history(view,s.output());
        for(var d:past)if(d.actor().equals(actor)&&d.choice().operation().equals(choice.operation())){
            require(d.choice().equals(choice)); return d;
        }
        require(versions.entries(t,p,BRIEF_RECEIPT,op).isEmpty());
        var prepared=versions.entries(t,p,BRIEF_REVIEW,id("review",op));
        if(!prepared.isEmpty())require(versions.read(t,p,BRIEF_REVIEW,prepared.getFirst().pin()).equals(choice));
        if(s.draft().refreshLabels()!=null)sources.lockLabelSelection(t,p);
        var proposal=preview(t,p,s,view);
        require(s.head()!=null && s.head()==proposal.head() && proposal.digest().equals(choice.digest()));
        if(prepare){
            if(prepared.isEmpty())versions.save(t,p,BRIEF_REVIEW,id("review",op),0,s.output().name(),choice);
            return null;
        }
        IllustratedArticles.Receipt article=null;
        StoryboardLibrary.Pin board=null;
        if(choice.verdict()==Verdict.ACCEPT){
            if(s.output()==Output.ARTICLE){
                var doc=new IllustratedArticles.Document(s.draft().title(),s.draft().lines(),proposal.target());
                article=articles.save(t,p,id("adopt",choice.operation()),new IllustratedArticles.Edit(id("document",s.key()),
                        proposal.head(),doc));
            } else {
                marks.lockForReview(t,p);
                var mark=marks.current(t,p,view.run().brief());
                var version=boards.save(t,p,accepted(past).map(d->d.board().boardId()).orElse(null),proposal.head(),
                        storyboard(s.key(),mark,s.draft(),proposal.stage()));
                board=new StoryboardLibrary.Pin(version.boardId(),version.version(),version.contentDigest(),StoryboardLibrary.SelectionMode.PINNED_HISTORY);
            }
        }
        var decision=new Decision(choice,actor,article,board);
        versions.save(t,p,BRIEF_RECEIPT,op,0,s.output().name(),new Operation(digest(choice)));
        versions.save(t,p,BRIEF_DECISION,id(s.output().name(),s.key()),s.prior(),s.output().name(),decision);
        return decision;
    }
    static StoryboardDraft storyboard(UUID key,SourceInterest.Mark mark,Draft draft,Stage stage){
        var src=mark.source();
        var source=new StoryboardDraft.Source(src.artifactId(),src.contentDigest(),src.streamId());
        var window=new StoryboardDraft.Window(mark.start(),mark.end());
        var scenes=new ArrayList<StoryboardDraft.Scene>();
        var shots=new ArrayList<StoryboardDraft.Intent>();
        var cards=new ArrayList<StoryboardDraft.Card>();
        var candidates=new ArrayList<StoryboardDraft.Candidate>();
        for(String line:draft.lines()){
            int n=shots.size()+1;
            var scene=id("scene"+n,key);
            var card=id("card"+n,key);
            var framing=n==1?"Wide establishing view":"Detail view";
            scenes.add(new StoryboardDraft.Scene(scene,framing,line));
            var shot=new StoryboardDraft.Intent("beat-"+n,draft.title(),line,framing,
                    draft.styleOverride()==null?stage.style():draft.styleOverride(),null,List.of(),List.of(),List.of(),null);
            shots.add(shot);
            cards.add(new StoryboardDraft.Card(card,scene,shot.shotId(),line,window.duration(),null,null,List.of()));
            candidates.add(new StoryboardDraft.Candidate(id("take"+n,key),shot.shotId(),shot.version(),source,
                    window,framing,null,null,null,card));
        }
        return new StoryboardDraft(draft.title(),String.join("\n",draft.lines()),scenes,shots,candidates,cards,List.of());
    }
}
