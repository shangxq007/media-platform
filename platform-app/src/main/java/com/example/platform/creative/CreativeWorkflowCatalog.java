package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.workflow.CreativeDefinitions;
import com.example.platform.workflow.UserWorkflowDefinitionDto;
import com.example.platform.workflow.authorization.AuthorizationActions;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.shared.authorization.*;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
public class CreativeWorkflowCatalog {
    private final CreativeDefinitions definitions;
    private final AuthorizationDecisionPort permissions;
    private final TimelineProjectAuthorizationService access;

    public CreativeWorkflowCatalog(CreativeDefinitions definitions, AuthorizationDecisionPort permissions,
            TimelineProjectAuthorizationService access) {
        this.definitions = definitions;
        this.permissions = permissions;
        this.access = access;
    }

    CanonicalActor authorize(String tenant, String project, String id, AuthorizationActions action) {
        var actor = access.requireRead(tenant, project);
        permissions.requireAuthorized(new AuthorizationRequest(actor, action.action(),
                new AuthorizableResourceRef(AuthorizationResourceType.WORKFLOW_DEFINITION, id, tenant, project, null),
                new AuthorizationContext("web")));
        return actor;
    }

    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow unavailable in this project");
    }

    public void requireLayoutEdit(String tenant, String project, String id) {
        authorize(tenant, project, id, AuthorizationActions.WORKFLOW_DEFINITION_EDIT);
    }

    public UserWorkflowDefinitionDto definition(String tenant, String project, String id, int version) {
        authorize(tenant, project, id, AuthorizationActions.WORKFLOW_DEFINITION_READ);
        return definitions.lookup(tenant, project, id, version)
                .orElseThrow(CreativeWorkflowCatalog::unavailable);
    }

    public record Snapshot(UserWorkflowDefinitionDto definition, String planDigest, boolean editableProfile) {
        com.example.platform.workflow.CreativeProfile.Definition ports() { return definition; }
    }

    public Snapshot read(String tenant, String project, String id, int version) {
        authorize(tenant, project, id, AuthorizationActions.WORKFLOW_DEFINITION_READ);
        var result = definitions.inspect(tenant, project, id, version)
                .orElseThrow(CreativeWorkflowCatalog::unavailable);
        return new Snapshot(result.definition(), result.planDigest(), result.editableProfile());
    }

    public void requireDefinitionRead(String tenant, String project) {
        requireDefinitionRead(tenant, project, null);
    }

    void requireDefinitionRead(String tenant, String project, String id) {
        authorize(tenant, project, id, AuthorizationActions.WORKFLOW_DEFINITION_READ);
    }

    public List<UserWorkflowDefinitionDto> list(String tenant, String project) {
        requireDefinitionRead(tenant, project);
        return definitions.list(tenant, project);
    }
}
