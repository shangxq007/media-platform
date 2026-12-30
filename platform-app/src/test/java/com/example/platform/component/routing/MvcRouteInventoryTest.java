package com.example.platform.component.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "preview"})
class MvcRouteInventoryTest extends PostgresTestContainerSupport {

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Test
    void captureRouteInventory() {
        Map<RequestMappingInfo, HandlerMethod> handlerMethods =
                requestMappingHandlerMapping.getHandlerMethods();

        // The supervised test log owns this inventory, including on assertion failure.
        System.out.println("Total handler mappings: " + handlerMethods.size());
        handlerMethods.entrySet().stream()
                .map(entry -> entry.getKey() + " " + entry.getValue().getBeanType().getSimpleName()
                        + "." + entry.getValue().getMethod().getName())
                .sorted().forEach(System.out::println);
        assertEquals(List.of(), handlerMethods.keySet().stream().flatMap(info -> info.getPatternValues().stream())
                .filter(path -> path.contains("/caption-template/")).toList(),
                "The retired caption submission and lookup routes must remain absent");

        assertEquals(List.of(), handlerMethods.keySet().stream().flatMap(info -> info.getPatternValues().stream())
                .filter(path -> path.startsWith("/api/product/optimization/")).toList(),
                "Product workspace operations do not accept optimization traces");

        // AR-W2-PTEH / public-api-contract.tsv: the W2 V1 public surface exposes
        // exactly nine frozen routes under /api/tenants/{tenantId}/workflow-definitions.
        // Counted as the nine handler methods on UserWorkflowDefinitionController — the
        // authoritative signal for the frozen route surface (public-api-contract.tsv).
        long w2Routes = handlerMethods.values().stream()
                .filter(h -> h.getBeanType().getSimpleName()
                        .equals("UserWorkflowDefinitionController"))
                .map(h -> h.getMethod().getName())
                .distinct()
                .count();
        assertEquals((long) EXPECTED_W2_ROUTE_COUNT, w2Routes,
                "W2 public route count must be exactly " + EXPECTED_W2_ROUTE_COUNT
                        + " (public-api-contract.tsv)");

        assertSingleGetRoute(handlerMethods, "/healthz",
                "com.example.platform.health.HealthController", "liveness");
        assertSingleGetRoute(handlerMethods, "/readyz",
                "com.example.platform.health.HealthController", "readiness");
    }

    private static void assertSingleGetRoute(
            Map<RequestMappingInfo, HandlerMethod> handlerMethods,
            String path,
            String controllerType,
            String handlerMethod) {
        List<Map.Entry<RequestMappingInfo, HandlerMethod>> matchingRoutes = handlerMethods.entrySet()
                .stream()
                .filter(entry -> entry.getKey().getPatternValues().contains(path))
                .filter(entry -> {
                    Set<RequestMethod> methods = entry.getKey().getMethodsCondition().getMethods();
                    return methods.isEmpty() || methods.contains(RequestMethod.GET);
                })
                .toList();

        assertEquals(1, matchingRoutes.size(),
                "effective application route inventory must contain exactly one GET " + path);

        Map.Entry<RequestMappingInfo, HandlerMethod> route = matchingRoutes.get(0);
        assertEquals(Set.of(path), route.getKey().getPatternValues(),
                "route must declare exactly path " + path);
        assertEquals(Set.of(RequestMethod.GET), route.getKey().getMethodsCondition().getMethods(),
                path + " must declare exactly the GET method");
        assertEquals(controllerType, route.getValue().getBeanType().getName(),
                path + " must be owned by " + controllerType);
        assertEquals(handlerMethod, route.getValue().getMethod().getName(),
                path + " must be handled by " + controllerType + "." + handlerMethod);
    }

    private static final int EXPECTED_W2_ROUTE_COUNT = 9;
}
