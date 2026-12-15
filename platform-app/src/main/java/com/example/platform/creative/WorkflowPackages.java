package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;

import static com.example.platform.creative.ProjectCreativeVersions.Kind.*;
import static com.example.platform.workflow.authorization.AuthorizationActions.*;
import static com.example.platform.creative.ReviewedContent.*;
import com.example.platform.workflow.UserWorkflowDefinitionDto;
import com.example.platform.workflow.CreativeDefinitions;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.workflow.CreativeProfile;
import java.awt.Font;
import java.io.ByteArrayInputStream;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Authenticated, private reference packages. File content never supplies code or project permissions. */
@Service
@Transactional
public class WorkflowPackages {
    private final ProjectCreativeVersions versions;
    private final CreativeWorkflowCatalog catalog;
    private final CreativeDefinitions definitions;
    private final CreativeRecipeLibrary recipes;
    private final TimelineProjectAuthorizationService access;

    public WorkflowPackages(ProjectCreativeVersions versions,CreativeWorkflowCatalog catalog,
            CreativeDefinitions definitions,CreativeRecipeLibrary recipes,TimelineProjectAuthorizationService access){
        this.versions=versions; this.catalog=catalog; this.definitions=definitions; this.recipes=recipes; this.access=access;
    }

    public record Publish(String definitionId,int version,CreativeProcess.Recipe recipe,UUID templateId,int prior) {}
    public record Descriptor(String type,String identity,int version,String digest,String resolution,List<String> requires) {}
    public record Contract(String format,UUID templateId,int version,String compatibility,List<Descriptor> dependencies,
            List<UserWorkflowDefinitionDto.ParameterDto> roles,List<String> outputs,List<String> actions,
            List<String> rights,String cost,String egress,String disclosure,String lineage) {}
    public record Manifest(Contract contract,String digest) {}
    public record PackageFile(Pin pin,Manifest manifest) {}
    public record Selection(String sourceProject,PackageFile file) {}
    public record Inspection(Manifest manifest,boolean recipeAvailable,List<String> missing) {}
    public record Install(Selection selection,UUID instanceId,int prior,String fontBase64,String fontDigest,
                          boolean acceptPrivateUse,boolean localOnly) {}
    public record FontBinding(String digest,String family,String coverage) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="PrivateWorkflowInstance",
            requiredProperties={"instanceId","generation","sourceProject","file","definitionId"})
    public record Instance(UUID instanceId,int generation,String sourceProject,PackageFile file,String definitionId,
                           FontBinding font,CreativeProcess.Recipe recipe) {}
    public record Installed(Pin pin,Instance instance,UserWorkflowDefinitionDto draft) {}

    private CreativeRecipeLibrary.Version recipe(String t,String p,CreativeProcess.Recipe r) {
        if (r==null) throw new IllegalArgumentException("Choose one animation recipe");
        var rows=recipes.list(t,p).stream().filter(v -> !v.archived() && v.recipeId().equals(r.recipeId())
                && v.version()==r.version() && v.contentDigest().equals(r.contentDigest())).toList();
        if(rows.size()!=1) throw new IllegalArgumentException("Recipe missing, revoked or ambiguous");
        var version=rows.getFirst();
        var slots=version.definition().slots();
        if(slots.size()!=1 || slots.getFirst().edits().stream().noneMatch(e->e.primitive()==CreativeRecipeDefinition.Primitive.CHANNELS))
            throw new IllegalArgumentException("A single animated picture slot is required");
        return version;
    }

    private Manifest build(String t,String p,Publish input) {
        var d=catalog.read(t,p,input.definitionId(),input.version());
        if (!"PUBLISHED".equals(d.definition().status()) || !d.editableProfile())
            throw new IllegalArgumentException("Choose a published creative workflow");
        var roles=d.definition().parameters();
        for(var role:roles){
            for(String label:List.of(role.name(),Objects.toString(role.defaultValueRef(),"Default")))
                if(!label.matches("[\\p{L}\\p{N} _-]{1,80}"))throw new IllegalArgumentException("Use portable plain role labels");
        }
        var actions = d.ports().nodes().stream().map(CreativeProfile.Step::nodeType).sorted().toList();
        Contract contract;
        if (d.ports().usesTypedPorts()) {
            if (input.recipe()!=null) throw new IllegalArgumentException("No declared recipe role");
            var graph = new Descriptor("workflow.node.v2",input.definitionId(),input.version(),d.planDigest(),
                    "authorized-copy",d.ports().parameters().stream().map(CreativeProfile.Input::parameterId).toList());
            var outputs = new ArrayList<String>();
            if (actions.contains("RETURN_MARK")) outputs.add("evidence");
            if (actions.contains("PREPARE_PROPOSAL")) outputs.add("reviewed-proposal");
            contract = new Contract("private-creative-package.v2",input.templateId(),input.prior()+1,
                    "definition-2 / plan-1 / " + CreativeProfile.VERSION, List.of(graph),roles,outputs,actions,
                    List.of("inspect","private-use","private-copy-adapt","no-commercial-use","no-redistribution"),
                    "0 external calls / 0 paid units / compute unmetered", "none",
                    "Bind the declared roles with current permissions in the receiving project.",
                    "template revision "+input.prior());
        } else {
            var r=recipe(t,p,input.recipe());
            if (!r.ownerProjectId().equals(p)) throw new IllegalArgumentException("No redistribution of shared recipes");
            var graph=new Descriptor("workflow.node.v2",input.definitionId(),input.version(),d.planDigest(),
                    "authorized-copy",List.of("animation","title-font","mark","target"));
            var animation=new Descriptor("animation",r.recipeId(),r.version(),"sha256:"+r.contentDigest(),"authorized-reference",List.of("target"));
            var font=new Descriptor("title-font","sfnt-basic-latin",1,"sha256:"+digest("sfnt-basic-latin.v1"),
                    "user-supplied-replaceable",List.of());
            contract=new Contract("private-creative-package.v1",input.templateId(),input.prior()+1,"definition-2 / plan-1 / creative.v1",
                    List.of(graph,animation,font),roles,List.of("proposal-or-evidence","independent-sound:preserve"),
                    actions,
                    List.of("inspect","private-use","private-copy-adapt","no-commercial-use","no-redistribution"),
                    "0 external calls / 0 paid units / compute unmetered","none",
                    "Original mark and one picture placement required in receiving project. Seconds are rational. Sound optional.",
                    "template revision "+input.prior());
        }
        return new Manifest(contract,"sha256:"+fingerprint(contract));
    }

    public PackageFile publish(String t,String p,Publish input) {
        catalog.authorize(t,p,input.definitionId(),WORKFLOW_DEFINITION_PUBLISH);
        if(input.templateId()==null||input.prior()<0)throw new IllegalArgumentException("Template identity required");
        var manifest=build(t,p,input);
        if(input.prior()>0){
            var prior=versions.versions(t,p,WORKFLOW_TEMPLATE,input.templateId()).stream().filter(e->e.pin().version()==input.prior())
                    .findFirst().orElseThrow();
            var old=versions.read(t,p,WORKFLOW_TEMPLATE,prior.pin(),Manifest.class).contract().dependencies().getFirst();
            if (!old.identity().equals(input.definitionId()) || old.version()>=input.version())
                throw new IllegalArgumentException("Publish a newer version in the same workflow lineage");
        }
        var pin=versions.save(t,p,WORKFLOW_TEMPLATE,input.templateId(),input.prior(),"Private workflow template",manifest);
        return new PackageFile(pin,manifest);
    }

    public List<PackageFile> exports(String t,String p) {
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_READ);
        return versions.allVersions(t,p,WORKFLOW_TEMPLATE).stream().map(e ->
                new PackageFile(e.pin(),versions.read(t,p,WORKFLOW_TEMPLATE,e.pin(),Manifest.class))).toList();
    }

    /** A manual proposal cites a published package. It never represents a run or a gate decision. */
    void verifyProposalSource(String tenant, String project, CreativeProposalDraft.RecipeUse use) {
        var source = use.template();
        var manifest = versions.read(tenant, project, WORKFLOW_TEMPLATE, source.pin(), Manifest.class);
        var flow = manifest.contract().dependencies().getFirst();
        var animation = recipe(manifest);
        if (animation == null || !flow.identity().equals(source.workflowId())
                || flow.version() != source.workflowVersion() || !flow.digest().equals(source.workflowDigest())
                || !animation.recipeId().equals(use.recipeId()) || animation.version() != use.version()
                || !animation.contentDigest().equals(use.contentDigest())) {
            throw new IllegalArgumentException("Proposal bindings do not match this workflow template");
        }
        var current = catalog.read(tenant, project, flow.identity(), flow.version());
        if (!current.editableProfile() || !"PUBLISHED".equals(current.definition().status())
                || !flow.digest().equals(current.planDigest())) throw CreativeWorkflowCatalog.unavailable();
    }

    private static boolean composed(Manifest manifest) {
        return "private-creative-package.v2".equals(manifest.contract().format());
    }

    private static CreativeProcess.Recipe recipe(Manifest manifest) {
        if (composed(manifest)) return null;
        var d=manifest.contract().dependencies().get(1);
        return new CreativeProcess.Recipe(d.identity(),d.version(),d.digest().substring(7));
    }

    public Inspection inspect(String t,String p,Selection selection) {
        access.requireRead(t,p);
        var source=selection.sourceProject();
        if(p.equals(source)) throw new IllegalArgumentException("Choose a different source project");
        var file=selection.file();
        var trusted=versions.read(t,source,WORKFLOW_TEMPLATE,file.pin(),Manifest.class);
        if(!trusted.equals(file.manifest()))throw new IllegalArgumentException("Package differs from authorized manifest");
        var d=trusted.contract().dependencies().getFirst();
        var r=recipe(trusted);
        var rebuilt=build(t,source,new Publish(d.identity(),d.version(),r,file.pin().assetId(),file.pin().version()-1));
        if(!trusted.equals(rebuilt))throw new IllegalArgumentException("Dependency closure changed");
        if (composed(trusted)) {
            List<? extends CreativeProfile.Input> roles = trusted.contract().roles();
            return new Inspection(trusted,true,roles.stream()
                    .map(role -> role.name()+" · "+role.type()).toList());
        }
        boolean available=recipes.list(t,p).stream().anyMatch(v->v.recipeId().equals(r.recipeId()) && v.version()==r.version()
                && v.contentDigest().equals(r.contentDigest()) && !v.archived());
        return new Inspection(trusted,available,available?List.of("Local title font","Project mark and placement","Local budget"):
                List.of("Recipe grant from source owner","Local title font","Project mark and placement","Local budget"));
    }

    static FontBinding font(String encoded,String digest) {
        if(encoded==null || encoded.length()>4000000)throw new IllegalArgumentException("Choose a licensed TrueType font under 3 MB");
        try {
            byte[] data=Base64.getDecoder().decode(encoded);
            var hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
            if(!hash.equals(digest))throw new IllegalArgumentException("Font digest mismatch");
            var font=Font.createFont(Font.TRUETYPE_FONT,new ByteArrayInputStream(data));
            for(int c=32;c<=126;c++)if(!font.canDisplay(c))throw new IllegalArgumentException("Missing Basic Latin glyphs");
            return new FontBinding(hash,font.getFamily(Locale.ROOT),"Basic Latin 32–126");
        }catch(java.io.IOException|java.awt.FontFormatException|java.security.NoSuchAlgorithmException invalid){
            throw new IllegalArgumentException("Incompatible title font");
        }
    }

    public Installed receipt(String t,String p,UUID id,int generation) {
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_EDIT);
        var pin=versions.installationReceipt(t,p,id,generation);
        var instance=versions.read(t,p,WORKFLOW_INSTANCE,pin,Instance.class);
        if (!inspect(t,p,new Selection(instance.sourceProject(),instance.file())).recipeAvailable())
            throw CreativeWorkflowCatalog.unavailable();
        var draft=catalog.definition(t,p,instance.definitionId(),1);
        return new Installed(pin,instance,draft);
    }

    public Installed install(String t,String p,Install command) {
        var actor=catalog.authorize(t,p,null,WORKFLOW_DEFINITION_EDIT);
        access.requireWrite(t,p);
        var selection=command.selection();
        var inspected=inspect(t,p,selection);
        if(!command.localOnly() || !command.acceptPrivateUse() || !inspected.recipeAvailable() || command.instanceId()==null)
            throw new IllegalArgumentException("Private copy consent, local-only budget and recipe grant required");
        boolean needsFont = !composed(inspected.manifest());
        if (!needsFont && (command.fontBase64()!=null || command.fontDigest()!=null))
            throw new IllegalArgumentException("Unexpected font dependency");
        var font = needsFont ? font(command.fontBase64(),command.fontDigest()) : null;
        if(command.prior()<0 || command.prior()==Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid instance generation");
        versions.lockInstallation(t,p,command.instanceId());
        var history=versions.versions(t,p,WORKFLOW_INSTANCE,command.instanceId());
        int head=history.isEmpty()?0:history.getFirst().pin().version();
        if(head>command.prior()){
            var accepted=receipt(t,p,command.instanceId(),command.prior()+1);
            var old=accepted.instance();
            if(!old.sourceProject().equals(selection.sourceProject()) || !old.file().equals(selection.file())
                    || !Objects.equals(old.font(),font) || !Objects.equals(old.recipe(),recipe(inspected.manifest())))
                throw new IllegalArgumentException("Conflicting installation intent");
            return accepted;
        }
        if(head!=command.prior()) throw new IllegalArgumentException("Instance generation unavailable");
        if(command.prior()>0){
            var old=instances(t,p).stream().filter(v->v.instanceId().equals(command.instanceId())
                    && v.generation()==command.prior()).findFirst().orElseThrow();
            if(!old.sourceProject().equals(selection.sourceProject()) || !old.file().pin().assetId().equals(selection.file().pin().assetId())
                    || old.file().pin().version()>=selection.file().pin().version())
                throw new IllegalArgumentException("Upgrade one instance to a newer version of this template");
        }
        var ref=inspected.manifest().contract().dependencies().getFirst();
        catalog.authorize(t, selection.sourceProject(), ref.identity(), WORKFLOW_DEFINITION_READ);
        var copy=definitions.copyPublished(t,p,selection.sourceProject(),ref.identity(),ref.version(),
                selection.file().pin().version(),actor.actorId());
        var instance=new Instance(command.instanceId(),command.prior()+1,selection.sourceProject(),selection.file(),
                copy.definitionId(),font,recipe(inspected.manifest()));
        var pin=versions.save(t,p,WORKFLOW_INSTANCE,command.instanceId(),command.prior(),"Private workflow instance",instance);
        return new Installed(pin,instance,copy);
    }

    public List<Instance> instances(String t,String p){
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_READ);
        return versions.allVersions(t,p,WORKFLOW_INSTANCE).stream()
                .map(e->versions.read(t,p,WORKFLOW_INSTANCE,e.pin(),Instance.class)).toList();
    }

    public Optional<Instance> check(String t,String p,CreativeProcess.Intent intent) {
        var bound=instances(t,p).stream().filter(x->x.definitionId().equals(intent.definitionId())).findFirst();
        bound.ifPresent(x->{
            if (intent.composed() != composed(x.file().manifest()))
                throw new IllegalArgumentException("Package and workflow profile differ");
            if (!intent.composed()) {
                if (!x.recipe().equals(intent.recipe()) || !intent.title().matches("[ -~]{1,100}"))
                    throw new IllegalArgumentException("Use the bound recipe and a title supported by the replacement font");
                recipe(t,p,x.recipe());
            }
            if (!inspect(t,p,new Selection(x.sourceProject(),x.file())).recipeAvailable())
                throw new IllegalArgumentException("Package rights unavailable");
        });
        return bound;
    }

    void verifyRunBindings(String tenant, String project, String definitionId,
            com.fasterxml.jackson.databind.JsonNode target, CreativeProcess.Recipe recipe) {
        if (target.has("instance")) {
            if (!target.required("instance").isTextual()) throw CreativeWorkflowCatalog.unavailable();
            var instance = UUID.fromString(target.get("instance").textValue());
            var key = ProjectCreativeVersions.Kind.WORKFLOW_INSTANCE;
            var installed = versions.versions(tenant,project,key,instance).stream()
                    .map(e -> versions.read(tenant,project,key,e.pin(),WorkflowPackages.Instance.class))
                    .filter(x -> x.definitionId().equals(definitionId)).findFirst().orElseThrow(CreativeWorkflowCatalog::unavailable);
            var pin = ProjectCreativeVersions.pin(target.required("template"));
            if (!pin.equals(installed.file().pin())) throw CreativeWorkflowCatalog.unavailable();
            var manifest = versions.read(tenant, installed.sourceProject(), ProjectCreativeVersions.Kind.WORKFLOW_TEMPLATE,
                    pin, WorkflowPackages.Manifest.class);
            if (!manifest.equals(installed.file().manifest())) throw CreativeWorkflowCatalog.unavailable();
            var dependency = manifest.contract().dependencies().getFirst();
            catalog.definition(tenant,installed.sourceProject(),dependency.identity(),dependency.version());
        }

        if (recipe!=null && recipes.list(tenant,project).stream().noneMatch(r->r.recipeId().equals(recipe.recipeId())
                && r.version()==recipe.version() && r.contentDigest().equals(recipe.contentDigest()))) throw CreativeWorkflowCatalog.unavailable();
    }
}
