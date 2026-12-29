package com.example.platform.notification.infrastructure;

import com.example.platform.notification.app.NotificationChannelBindingService;
import com.example.platform.notification.domain.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationProviderRouterTest {
    private final NotificationChannelBindingService bindings = mock(NotificationChannelBindingService.class);
    private final DeliveryCommand request = new DeliveryCommand("event", "EMAIL", "subject", "body",
            Map.of("subscriberId", "recipient", "novuWorkflowId", "workflow"));

    @Test void unboundDoesNotDispatchEvenWithAnEnabledWorkflow() {
        var workflow = mock(NovuNotificationProvider.class);
        when(workflow.providerCode()).thenReturn("novu");
        when(workflow.isEnabled()).thenReturn(true);
        var router = new NotificationProviderRouter(bindings, List.of(workflow));
        assertEquals("UNAVAILABLE", router.route(request).status());
        verify(workflow, never()).send(any());
        assertEquals("UNAVAILABLE", new NotificationProviderRouter(bindings, List.of()).route(request).status());
    }

    @Test void verifiedRouteInvokesOnlyTheBoundChannelAndPreservesUncertainty() {
        var wrong = mock(NotificationProvider.class);
        var chosen = mock(NotificationProvider.class);
        when(wrong.providerCode()).thenReturn("another");
        when(chosen.providerCode()).thenReturn("selected");
        when(chosen.channel()).thenReturn("EMAIL");
        when(chosen.send(request)).thenReturn(new DeliveryResult("UNCERTAIN", "lost reply"));
        when(bindings.verifiedProvider("recipient", "EMAIL")).thenReturn(Optional.of("selected"));
        var router = new NotificationProviderRouter(bindings, List.of(wrong, chosen));
        assertEquals("UNCERTAIN", router.route(request).status());
        verify(chosen).send(request);
        verify(wrong, never()).send(any());
    }

    @Test void missingRecipientAndInboxNeverUseAnExternalChannel() {
        var router = new NotificationProviderRouter(bindings, List.of());
        for (var command : List.of(new DeliveryCommand("e", "EMAIL", "s", "b", Map.of()),
                new DeliveryCommand("e", "IN_APP", "s", "b", request.metadata()))) {
            assertEquals("UNAVAILABLE", router.route(command).status());
        }
        verifyNoInteractions(bindings);
    }

    @Test void incompatibleChannelAndDuplicateProviderCodesFailClosed() {
        var sms = mock(NotificationProvider.class);
        when(sms.providerCode()).thenReturn("sms");
        when(sms.channel()).thenReturn("SMS");
        when(bindings.verifiedProvider("recipient", "EMAIL")).thenReturn(Optional.of("sms"));
        assertEquals("UNAVAILABLE", new NotificationProviderRouter(bindings, List.of(sms)).route(request).status());
        assertThrows(IllegalStateException.class, () -> new NotificationProviderRouter(bindings, List.of(sms, sms)));
        verify(sms, never()).send(any());
    }
}
