package com.example.platform.notification.app;

import com.example.platform.notification.test.NotificationTestBase;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.notification.domain.NotificationChannelBinding;
import com.example.platform.notification.domain.NotificationSubscription;
import com.example.platform.notification.infrastructure.WebhookUrlValidator;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.notification.api.NotificationController;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.example.platform.shared.web.PlatformException;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationAccessDecisionTest extends NotificationTestBase {

    private NotificationChannelBindingService bindingService;
    private NotificationSubscriptionService subscriptionService;
    private AuditPort audit;

    private NotificationEventCatalogService catalogService;

    @BeforeEach
    void setUp() {
        audit = mock(AuditPort.class);
        WebhookUrlValidator webhookUrlValidator = mock(WebhookUrlValidator.class);

        bindingService = new NotificationChannelBindingService(dsl, audit, webhookUrlValidator);

        // Create catalog service with event definitions
        catalogService = new NotificationEventCatalogService(dsl);
        catalogService.init();

        subscriptionService = new NotificationSubscriptionService(dsl, audit, catalogService);
    }

    @Test
    void personalRoutesExposeOnlyTheMaskedBindingAndVisibleCatalog() throws Exception {
        var controller = new NotificationController(null, null, catalogService, bindingService,
                subscriptionService, null, null, null);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        String address = "personal-user@example.invalid";
        var binding = bindingService.createBinding("owner", "EMAIL", address);
        assertEquals(1, dsl.execute("update notification.notification_channel_binding set provider=? where id=?",
                "internal-route", binding.bindingId()));
        var channels = mvc.perform(get("/api/me/notification-channels").requestAttr("jwt.subject", "owner"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bindingId").value(binding.bindingId()))
                .andExpect(jsonPath("$[0].destinationMasked").value("pe***@example.invalid"))
                .andExpect(jsonPath("$[0].destinationEncrypted").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].provider").doesNotHaveJsonPath())
                .andReturn().getResponse().getContentAsString();
        assertFalse(channels.contains(address));
        assertFalse(channels.contains("internal-route"));
        mvc.perform(get("/api/me/notification-channels").requestAttr("jwt.subject", "other")
                .header("X-User-ID", "owner")).andExpect(status().isOk()).andExpect(content().json("[]"));
        String event = "render.job.completed";
        assertEquals(1, dsl.execute("update notification.notification_event_definition "
                + "set novu_workflow_id=?, local_template_key=? where event_key=?", "internal-route", "template", event));
        var catalog = mvc.perform(get("/api/notifications/events")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(catalog.contains(event));
        assertFalse(catalog.contains("internal-route"));
        assertFalse(catalog.contains("system.announcement"));
        assertFalse(catalog.contains("localTemplateKey"));
        mvc.perform(get("/api/notifications/events/" + event)).andExpect(status().isOk())
                .andExpect(jsonPath("$.eventKey").value(event))
                .andExpect(jsonPath("$.novuWorkflowId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.localTemplateKey").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.requiredPermissions").doesNotHaveJsonPath());
        assertEquals(404, assertThrows(PlatformException.class,
                () -> controller.getEventDetail("system.announcement")).getErrorCode().status());
        catalogService.archive(event);
        assertEquals(404, assertThrows(PlatformException.class,
                () -> controller.getEventDetail(event)).getErrorCode().status());
    }

    @Test
    void personalEditsReturnStoredDefaultsAndPreserveUnrelatedOptOuts() throws Exception {
        var preferences = new NotificationPreferenceService(dsl, audit);
        var controller = new NotificationController(null, null, catalogService, bindingService,
                subscriptionService, preferences, null, null);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        String subscription = "/api/me/notification-subscriptions/render.job.completed";
        mvc.perform(put(subscription).requestAttr("jwt.subject", "owner")
                .contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        assertTrue(subscriptionService.listUserSubscriptions("owner").isEmpty());
        mvc.perform(put(subscription).requestAttr("jwt.subject", "owner")
                .contentType("application/json").content("{\"enabled\":true}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.channels[0]").value("IN_APP")).andExpect(jsonPath("$.channels[1]").value("EMAIL"));

        var before = preferences.updatePreferences("owner", false, Map.of("EMAIL", false),
                Map.of("render.job.completed", false), "22:00", "07:00", "UTC", "DAILY", false);
        reset(audit);
        mvc.perform(put("/api/me/notification-preferences").requestAttr("jwt.subject", "owner")
                .contentType("application/json").content("{\"digestMode\":\"HOURLY\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.globalEnabled").value(false))
                .andExpect(jsonPath("$.criticalOverride").value(false)).andExpect(jsonPath("$.digestMode").value("HOURLY"));
        var after = preferences.getPreferences("owner");
        assertEquals(before.preferenceId(), after.preferenceId());
        assertEquals(before.channelEnabled(), after.channelEnabled());
        assertEquals(before.eventEnabled(), after.eventEnabled());
        assertEquals(before.quietHoursStart(), after.quietHoursStart());
        assertEquals(before.quietHoursEnd(), after.quietHoursEnd());
        assertEquals(before.quietHoursTimezone(), after.quietHoursTimezone());
        verify(audit).record("USER", "NOTIFICATION_PREFERENCE_UPDATED", "NOTIFICATION", "PREFERENCE", "owner",
                Map.of("userId", "owner", "globalEnabled", false, "digestMode", "HOURLY", "criticalOverride", false));
        assertTrue(preferences.getPreferences("other").globalEnabled());
    }

    @Test
    void userCanOnlyAccessOwnSubscriptions() {
        subscriptionService.createSubscription("user-1", "render.job.completed", true, List.of("EMAIL"));
        subscriptionService.createSubscription("user-2", "render.job.completed", true, List.of("SMS"));

        List<NotificationSubscription> user1Subs = subscriptionService.listUserSubscriptions("user-1");
        assertEquals(1, user1Subs.size());
        assertEquals("user-1", user1Subs.get(0).userId());

        List<NotificationSubscription> user2Subs = subscriptionService.listUserSubscriptions("user-2");
        assertEquals(1, user2Subs.size());
        assertEquals("user-2", user2Subs.get(0).userId());
    }

    @Test
    void userCannotAccessOthersChannelBindings() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        Optional<NotificationChannelBinding> found = bindingService.findBinding(binding.bindingId(), "user-1");
        assertTrue(found.isPresent(), "Owner should find their own binding");

        Optional<NotificationChannelBinding> notFound = bindingService.findBinding(binding.bindingId(), "user-2");
        assertTrue(notFound.isEmpty(), "Other user should not find someone else's binding");
    }

    @Test
    void userCannotUpdateOthersBinding() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        PlatformException ex = assertThrows(PlatformException.class, () ->
                bindingService.updateBinding(binding.bindingId(), "user-2", "hacked@evil.com"));

        assertEquals("NOTIFICATION-404-003", ex.getErrorCode().code());
    }

    @Test
    void userCannotDeleteOthersBinding() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        PlatformException ex = assertThrows(PlatformException.class, () ->
                bindingService.deleteBinding(binding.bindingId(), "user-2"));

        assertEquals("NOTIFICATION-404-003", ex.getErrorCode().code());
    }

    @Test
    void userCannotDisableOthersBinding() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        PlatformException ex = assertThrows(PlatformException.class, () ->
                bindingService.disableBinding(binding.bindingId(), "user-2", "malicious"));

        assertEquals("NOTIFICATION-404-003", ex.getErrorCode().code());
    }

    @Test
    void userCannotVerifyOthersBinding() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        PlatformException ex = assertThrows(PlatformException.class, () ->
                bindingService.verifyBinding(binding.bindingId(), "user-2"));

        assertEquals("NOTIFICATION-404-003", ex.getErrorCode().code());
    }

    @Test
    void listBindingsReturnsOnlyOwn() {
        bindingService.createBinding("user-1", "EMAIL", "user1@example.com");
        bindingService.createBinding("user-2", "SMS", "+1234567890");

        List<NotificationChannelBinding> user1Bindings = bindingService.listUserBindings("user-1");
        assertEquals(1, user1Bindings.size());
        assertEquals("user-1", user1Bindings.get(0).userId());
        assertEquals("EMAIL", user1Bindings.get(0).channelType());
    }

    @Test
    void accessDeniedReturnsReasonCode() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        PlatformException ex = assertThrows(PlatformException.class, () ->
                bindingService.deleteBinding(binding.bindingId(), "user-2"));

        assertNotNull(ex.getErrorCode());
        assertTrue(ex.getErrorCode().code().startsWith("NOTIFICATION-"));
    }

    @Test
    void userCannotSubscribeToSystemOnlyEvent() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.createSubscription("user-1", "system.announcement", true, List.of("IN_APP")));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
    }

    @Test
    void criticalEventNotSubscribable() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.createSubscription("user-1", "security.suspicious_activity", false, List.of("EMAIL")));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
    }

    @Test
    void errorCodeHasCorrectModule() {
        NotificationChannelBinding binding = bindingService.createBinding(
                "user-1", "EMAIL", "user1@example.com");

        PlatformException ex = assertThrows(PlatformException.class, () ->
                bindingService.deleteBinding(binding.bindingId(), "user-2"));

        assertTrue(ex.getErrorCode().code().startsWith("NOTIFICATION-"));
    }
}
