package com.example.platform.ai.app;

import static org.junit.jupiter.api.Assertions.*;
import com.example.platform.ai.api.AiCapabilityUnavailable;
import com.example.platform.ai.domain.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ChatDispatchTest {
    @Test
    void noSecondDispatchAfterAnUncertainFirstCall() {
        var calls = new ArrayList<String>();
        ChatProvider first = request -> {
            calls.add("accepted");
            throw new IllegalStateException("acknowledgement lost");
        };
        ChatProvider second = request -> {
            calls.add("second");
            return new ChatResult("local", "local", "unexpected");
        };
        var service = new AiGatewayService(capability -> new RoutePlan(List.of(
                new RouteTarget("first"), new RouteTarget("next"))),
                Map.of("first", first, "next", second), null);
        assertThrows(AiCapabilityUnavailable.class, () -> service.chat("test", "inert"));
        assertEquals(List.of("accepted"), calls);
    }

    @Test
    void distinguishMissingRouteFromUncertainDispatch() throws Exception {
        var service = new AiGatewayService(capability -> new RoutePlan(List.of(new RouteTarget(capability))),
                Map.of("active", request -> { throw new IllegalStateException("inert"); }), null);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new com.example.platform.ai.api.AiController(service)).build();
        for (var capability : List.of("active", "absent")) {
            var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post("/api/ai/chat").contentType("application/json")
                    .content("{\"capability\":\"" + capability + "\",\"prompt\":\"example\"}"))
                    .andReturn().getResponse();
            assertEquals(503, response.getStatus());
            assertTrue(response.getContentAsString().contains("AI_CAPABILITY_UNAVAILABLE"));
            assertEquals(capability.equals("active"), response.getContentAsString().contains("UNKNOWN"));
        }
    }

    @Test
    void absentTargetsCanBeSkippedAndExplicitRequestsAreDistinct() {
        var calls = new ArrayList<String>();
        var service = new AiGatewayService(capability -> new RoutePlan(List.of(
                new RouteTarget("missing"), new RouteTarget("next"))),
                Map.of("next", request -> {
                    calls.add(request.prompt());
                    return new ChatResult("local", "local", "ack");
                }), null);
        for (int i = 0; i < 2; i++) assertEquals("ack", service.chat("test", "same").content());
        assertEquals(List.of("same", "same"), calls);
    }

    @Test
    void scriptDispatchDoesNotRepeatAnUncertainCallOrReportSuccessfulUsage() throws Exception {
        var calls = new ArrayList<String>();
        var targets = new ArrayList<>(List.of(new RouteTarget("missing"), new RouteTarget("stubChatProvider"),
                new RouteTarget("first"), new RouteTarget("next")));
        var plan = new RoutePlan(targets);
        targets.clear();
        assertThrows(UnsupportedOperationException.class, plan.targets()::clear);
        ChatProvider first = request -> {
            calls.add(request.capability());
            throw new IllegalStateException("acknowledgement lost");
        };
        ChatProvider unexpected = request -> fail("unexpected dispatch");
        var service = new AiGatewayService(capability -> plan,
                Map.of("first", first, "next", unexpected, "stubChatProvider", unexpected),
                usage -> fail("uncertain acceptance must not emit successful usage"));
        var error = assertThrows(AiCapabilityUnavailable.class,
                () -> service.generateScript("example", "profile", "tenant"));
        assertTrue(error.outcomeUnknown());
        assertEquals(List.of("script-generation"), calls);

        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new com.example.platform.ai.api.AiController(service)).build();
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/ai/generate-script").contentType("application/json")
                .content("{\"prompt\":\"example\"}")).andReturn().getResponse();
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("AI_CAPABILITY_UNAVAILABLE"));
        assertTrue(response.getContentAsString().contains("UNKNOWN"));
        assertFalse(response.getContentAsString().contains("acknowledgement"));
        assertEquals(List.of("script-generation", "script-generation"), calls);
    }

    @Test
    void absentReplyIsAlsoUncertain() {
        var service = new AiGatewayService(capability -> new RoutePlan(List.of(
                new RouteTarget("first"), new RouteTarget("next"))),
                Map.of("first", request -> null, "next", request -> fail("unexpected dispatch")),
                usage -> fail("unexpected usage"));
        assertTrue(assertThrows(AiCapabilityUnavailable.class,
                () -> service.generateScript("prompt", null, "tenant")).outcomeUnknown());
    }
}
