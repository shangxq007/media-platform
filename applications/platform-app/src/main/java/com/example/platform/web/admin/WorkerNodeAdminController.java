package com.example.platform.web.admin;

import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.app.PermissionService;
import com.example.platform.runtime.admin.WorkerNodePolicy;
import com.example.platform.runtime.admin.WorkerAdministration;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.TenantContext;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Hidden
@RestController
@RequestMapping("/api/v1/internal")
public class WorkerNodeAdminController {
    private final WorkerAdministration store;
    private final PermissionService permissions;
    private final CanonicalActorResolver actors;
    private final com.example.platform.identity.api.workspace.WorkspaceQueries workspaces;
    public WorkerNodeAdminController(WorkerAdministration store,PermissionService permissions,CanonicalActorResolver actors,
            com.example.platform.identity.api.workspace.WorkspaceQueries workspaces) {
        this.workspaces=workspaces;
        this.store=store;this.permissions=permissions;this.actors=actors;
    }
    private CanonicalActor require(String workspace,String permission) {
        var actor=actors.resolveCurrentActor().orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if(actor.actorType()!=ActorType.USER||!java.util.Objects.equals(TenantContext.get(),actor.tenantId())
                ||!permissions.hasPermission(actor.actorId(),actor.tenantId(),workspace,permission))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Workspace Worker permission required");
        return actor;
    }
    public record Inventory(List<WorkerNodePolicy.Node> nodes,boolean canManage) {}
    public record Change(Long expectedVersion,UUID requestId,WorkerNodePolicy policy) {}
    public record Workspace(String id,String name) {}
    @GetMapping("/worker-workspaces")
    List<Workspace> availableWorkspaces() {
        var actor=actors.resolveCurrentActor().orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if(actor.actorType()!=ActorType.USER||!java.util.Objects.equals(TenantContext.get(),actor.tenantId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return workspaces.listWorkspacesForUser(actor.actorId()).stream().filter(w->actor.tenantId().equals(w.tenantId())
                &&permissions.hasPermission(actor.actorId(),actor.tenantId(),w.id(),"worker.nodes.read"))
                .map(w->new Workspace(w.id(),w.name())).toList();
    }
    @GetMapping("/workspaces/{workspace}/worker-nodes")
    Inventory list(@PathVariable String workspace) {
        var actor=require(workspace,"worker.nodes.read");
        return new Inventory(store.list(actor.tenantId(),workspace),
                permissions.hasPermission(actor.actorId(),actor.tenantId(),workspace,"worker.nodes.manage"));
    }
    @GetMapping("/workspaces/{workspace}/worker-nodes/{id}")
    WorkerNodePolicy.Node detail(@PathVariable String workspace,@PathVariable String id) {
        var actor=require(workspace,"worker.nodes.read");
        return store.find(actor.tenantId(),workspace,id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @GetMapping("/workspaces/{workspace}/worker-nodes/{id}/active-work")
    List<WorkerAdministration.ActiveWork> activeWork(@PathVariable String workspace,@PathVariable String id) {
        var actor=require(workspace,"worker.nodes.read");
        return store.activeWork(actor.tenantId(),workspace,id);
    }
    @PutMapping("/workspaces/{workspace}/worker-nodes/{id}/policy")
    WorkerAdministration.Write change(@PathVariable String workspace,@PathVariable String id,@RequestBody Change change) {
        var actor=require(workspace,"worker.nodes.manage");
        if(change==null||change.policy()==null||change.requestId()==null||change.expectedVersion()==null||change.expectedVersion()<0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Policy, version and request ID required");
        try{return store.change(actor.tenantId(),workspace,id,actor.actorId(),change.expectedVersion(),change.requestId(),change.policy());}
        catch(WorkerAdministration.Conflict conflict){throw new ResponseStatusException(HttpStatus.CONFLICT,conflict.getMessage());}
        catch(java.util.NoSuchElementException missing){throw new ResponseStatusException(HttpStatus.NOT_FOUND);}
        catch(IllegalArgumentException invalid){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,invalid.getMessage());}
    }
}

