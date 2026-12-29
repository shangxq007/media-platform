package com.example.platform.notification.infrastructure;

import com.example.platform.notification.app.NotificationChannelBindingService;
import com.example.platform.notification.domain.DeliveryCommand;
import com.example.platform.notification.domain.DeliveryResult;
import com.example.platform.notification.domain.NotificationProvider;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class NotificationProviderRouter {
    private final NotificationChannelBindingService bindings;
    private final Map<String, NotificationProvider> providers;

    public NotificationProviderRouter(NotificationChannelBindingService bindings, List<NotificationProvider> providers) {
        this.bindings = bindings;
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(
                NotificationProvider::providerCode, Function.identity()));
    }

    public DeliveryResult route(DeliveryCommand command) {
        var metadata = command.metadata();
        if (metadata == null || !(metadata.get("subscriberId") instanceof String user) || user.isBlank()
                || command.channel() == null || command.channel().isBlank() || "IN_APP".equals(command.channel())) {
            return new DeliveryResult("UNAVAILABLE", "No external recipient");
        }
        var provider = bindings.verifiedProvider(user, command.channel()).map(providers::get).orElse(null);
        if (provider == null) return new DeliveryResult("UNAVAILABLE", "No verified route");
        if (provider instanceof NovuNotificationProvider novu) {
            if (!novu.isEnabled() || !(metadata.get("novuWorkflowId") instanceof String workflow) || workflow.isBlank()) {
                return new DeliveryResult("UNAVAILABLE", "Workflow unavailable");
            }
        } else if (!command.channel().equals(provider.channel())) {
            return new DeliveryResult("UNAVAILABLE", "Incompatible channel");
        }
        return provider.send(command);
    }
}
