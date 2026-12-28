package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;

import static com.example.platform.creative.ProjectCreativeVersions.Kind.*;
import static com.example.platform.workflow.authorization.AuthorizationActions.*;
import static com.example.platform.creative.ReviewedContent.*;
import com.example.platform.workflow.UserWorkflowDefinitionDto;
import com.example.platform.workflow.CreativeDefinitions;
import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.workflow.CreativeProfile;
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
    private final TimelineProjectAuthorizationService access;

    public WorkflowPackages(ProjectCreativeVersions versions,CreativeWorkflowCatalog catalog,
            CreativeDefinitions definitions,TimelineProjectAuthorizationService access){
        this.versions=versions; this.catalog=catalog; this.definitions=definitions; this.access=access;
    }

    public record Publish(String definitionId,int version,UUID templateId,int prior) {}
    public record Descriptor(String type,String identity,int version,String digest,String resolution,List<String> requires) {}
    public record Contract(String format,UUID templateId,int version,String compatibility,List<Descriptor> dependencies,
            List<UserWorkflowDefinitionDto.ParameterDto> roles,List<String> outputs,List<String> actions,
            List<String> rights,String cost,String egress,String disclosure,String lineage) {}
    public record Manifest(Contract contract,String digest) {}
    public record PackageFile(Pin pin,Manifest manifest) {}
    public record Selection(String sourceProject,PackageFile file) {}
    public record Inspection(Manifest manifest,List<String> missing) {}
    public record Install(Selection selection,UUID instanceId,int prior,
                          boolean acceptPrivateUse,boolean localOnly) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="PrivateWorkflowInstance",
            requiredProperties={"instanceId","generation","sourceProject","file","definitionId"})
    public record Instance(UUID instanceId,int generation,String sourceProject,PackageFile file,String definitionId,
            @com.fasterxml.jackson.annotation.JsonProperty("font")
            @io.swagger.v3.oas.annotations.media.Schema(hidden=true) com.fasterxml.jackson.databind.JsonNode reservedFont,
            @com.fasterxml.jackson.annotation.JsonProperty("recipe")
            @io.swagger.v3.oas.annotations.media.Schema(hidden=true) com.fasterxml.jackson.databind.JsonNode reservedTarget) {
        public Instance(UUID id, int generation, String source, PackageFile file, String definitionId) {
            this(id,generation,source,file,definitionId,null,null);
        }

        public Instance {
            // Preserve the null slots in v2 installation digests without accepting any binding.
            if (!composed(file.manifest()) || (reservedFont!=null && !reservedFont.isNull())
                    || (reservedTarget!=null && !reservedTarget.isNull()))
                throw new IllegalArgumentException("Unsupported workflow installation");
            reservedFont = null;
            reservedTarget = null;
        }
    }
    public record Installed(Pin pin,Instance instance,UserWorkflowDefinitionDto draft) {}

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
            throw new IllegalArgumentException("Only workflows with declared input roles can be packaged");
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
            var previous=versions.read(t,p,WORKFLOW_TEMPLATE,prior.pin(),Manifest.class);
            if (!composed(previous)) throw CreativeWorkflowCatalog.unavailable();
            var old=previous.contract().dependencies().getFirst();
            if (!old.identity().equals(input.definitionId()) || old.version()>=input.version())
                throw new IllegalArgumentException("Publish a newer version in the same workflow lineage");
        }
        var pin=versions.save(t,p,WORKFLOW_TEMPLATE,input.templateId(),input.prior(),"Private workflow template",manifest);
        return new PackageFile(pin,manifest);
    }

    public List<PackageFile> exports(String t,String p) {
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_READ);
        return versions.allVersions(t,p,WORKFLOW_TEMPLATE).stream().map(e ->
                new PackageFile(e.pin(),versions.read(t,p,WORKFLOW_TEMPLATE,e.pin(),Manifest.class))).filter(f -> composed(f.manifest())).toList();
    }

    private static boolean composed(Manifest manifest) {
        return "private-creative-package.v2".equals(manifest.contract().format());
    }

    public Inspection inspect(String t,String p,Selection selection) {
        access.requireRead(t,p);
        var source=selection.sourceProject();
        if(p.equals(source)) throw new IllegalArgumentException("Choose a different source project");
        var file=selection.file();
        var trusted=versions.read(t,source,WORKFLOW_TEMPLATE,file.pin(),Manifest.class);
        if(!trusted.equals(file.manifest()))throw new IllegalArgumentException("Package differs from authorized manifest");
        var d=trusted.contract().dependencies().getFirst();
        if (!composed(trusted)) throw CreativeWorkflowCatalog.unavailable();
        var rebuilt=build(t,source,new Publish(d.identity(),d.version(),file.pin().assetId(),file.pin().version()-1));
        if(!trusted.equals(rebuilt))throw new IllegalArgumentException("Dependency closure changed");
        List<? extends CreativeProfile.Input> roles = trusted.contract().roles();
        return new Inspection(trusted,roles.stream().map(role -> role.name()+" · "+role.type()).toList());
    }

    private Instance installed(String t, String p, Pin pin) {
        var raw = versions.read(t,p,WORKFLOW_INSTANCE,pin,com.fasterxml.jackson.databind.JsonNode.class);
        if (!"private-creative-package.v2".equals(raw.at("/file/manifest/contract/format").asText())
                || raw.hasNonNull("recipe") || raw.hasNonNull("font")) throw CreativeWorkflowCatalog.unavailable();
        return versions.read(t,p,WORKFLOW_INSTANCE,pin,Instance.class);
    }

    public Installed receipt(String t,String p,UUID id,int generation) {
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_EDIT);
        var pin=versions.installationReceipt(t,p,id,generation);
        var instance=installed(t,p,pin);
        inspect(t,p,new Selection(instance.sourceProject(),instance.file()));
        var draft=catalog.definition(t,p,instance.definitionId(),1);
        return new Installed(pin,instance,draft);
    }

    public Installed install(String t,String p,Install command) {
        var actor=catalog.authorize(t,p,null,WORKFLOW_DEFINITION_EDIT);
        access.requireWrite(t,p);
        var selection=command.selection();
        var inspected=inspect(t,p,selection);
        if(!command.localOnly() || !command.acceptPrivateUse() || command.instanceId()==null)
            throw new IllegalArgumentException("Private copy consent, local-only budget required");
        if(command.prior()<0 || command.prior()==Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid instance generation");
        versions.lockInstallation(t,p,command.instanceId());
        var history=versions.versions(t,p,WORKFLOW_INSTANCE,command.instanceId());
        int head=history.isEmpty()?0:history.getFirst().pin().version();
        if(head>command.prior()){
            var accepted=receipt(t,p,command.instanceId(),command.prior()+1);
            var old=accepted.instance();
            if(!old.sourceProject().equals(selection.sourceProject()) || !old.file().equals(selection.file()))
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
                copy.definitionId());
        var pin=versions.save(t,p,WORKFLOW_INSTANCE,command.instanceId(),command.prior(),"Private workflow instance",instance);
        return new Installed(pin,instance,copy);
    }

    public List<Instance> instances(String t,String p){
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_READ);
        return versions.allVersions(t,p,WORKFLOW_INSTANCE).stream()
                .filter(e -> "private-creative-package.v2".equals(versions.read(t,p,WORKFLOW_INSTANCE,e.pin(),
                        com.fasterxml.jackson.databind.JsonNode.class).at("/file/manifest/contract/format").asText()))
                .map(e -> installed(t,p,e.pin())).toList();
    }

    public Optional<Instance> check(String t,String p,CreativeProcess.Intent intent) {
        catalog.authorize(t,p,null,WORKFLOW_DEFINITION_READ);
        // A retired bound definition must never be treated as a free-standing workflow.
        var bound=versions.allVersions(t,p,WORKFLOW_INSTANCE).stream()
                .filter(e -> intent.definitionId().equals(versions.read(t,p,WORKFLOW_INSTANCE,e.pin(),
                        com.fasterxml.jackson.databind.JsonNode.class).required("definitionId").textValue()))
                .findFirst().map(e -> installed(t,p,e.pin()));
        bound.ifPresent(x->{
            if (intent.composed() != composed(x.file().manifest()))
                throw new IllegalArgumentException("Package and workflow profile differ");
            inspect(t,p,new Selection(x.sourceProject(),x.file()));
        });
        return bound;
    }

    void verifyRunBindings(String tenant, String project, String definitionId,
            com.fasterxml.jackson.databind.JsonNode target) {
        if (target.has("instance")) {
            if (!target.required("instance").isTextual()) throw CreativeWorkflowCatalog.unavailable();
            var instance = UUID.fromString(target.get("instance").textValue());
            var key = ProjectCreativeVersions.Kind.WORKFLOW_INSTANCE;
            var installed = versions.versions(tenant,project,key,instance).stream()
                    .map(e -> installed(tenant,project,e.pin()))
                    .filter(x -> x.definitionId().equals(definitionId)).findFirst().orElseThrow(CreativeWorkflowCatalog::unavailable);
            var pin = ProjectCreativeVersions.pin(target.required("template"));
            if (!pin.equals(installed.file().pin())) throw CreativeWorkflowCatalog.unavailable();
            var manifest = versions.read(tenant, installed.sourceProject(), ProjectCreativeVersions.Kind.WORKFLOW_TEMPLATE,
                    pin, WorkflowPackages.Manifest.class);
            if (!manifest.equals(installed.file().manifest())) throw CreativeWorkflowCatalog.unavailable();
            var dependency = manifest.contract().dependencies().getFirst();
            catalog.definition(tenant,installed.sourceProject(),dependency.identity(),dependency.version());
        }
    }
}
