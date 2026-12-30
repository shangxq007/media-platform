package com.example.platform.web.navigation;

import java.util.List;

/**
 * Canonical frontend routes aligned with {@code frontend/src/router/index.ts} and fallback navigation.
 */
final class NavigationCanonicalRoutes {

    private NavigationCanonicalRoutes() {}

    static List<FrontendRouteDefinition> definitions() {
        return List.of(
                // User / me portal
                route("me-dashboard", "/me", "UserDashboardPage", "Dashboard", "main", "📊", 10),
                route("me-projects", "/me/projects", "MyProjectsPage", "Projects", "main", "📁", 20),
                route("me-shared-resources", "/me/shared-resources", "MySharedResourcesPage", "Shared", "content", "🔗", 25),
                route("editor", "/", "EditorPage", "Editor", "main", "🎬", 30),
                route("project", "/project/:id", "EditorPage", "Project", "main", null, 35),
                route("me-publish", "/me/publish", "SocialPublishPage", "Publish", "content", "📱", 35),
                route("me-scheduler", "/me/scheduler", "PostSchedulerPage", "Scheduler", "content", "📅", 36),
                route("me-publish-history", "/me/publish-history", "PublishHistoryPage", "Publish History", "content", "📋", 37),
                route("me-exports", "/me/exports", "MyExportsPage", "Exports", "content", "📤", 40),
                route("me-analytics", "/me/analytics", "AnalyticsAssistantPage", "Analytics", "content", "📈", 45),
                route("me-reports", "/me/reports", "MyReportsPage", "Reports", "content", "📊", 90),
                route("me-capabilities", "/me/capabilities", "UserMyCapabilitiesPage", "Capabilities", "account", "🛡️", 50),
                route("me-usage", "/me/usage", "MyUsagePage", "Usage", "account", "📈", 60),
                route("me-billing", "/me/billing", "MyBillingPage", "Billing", "account", "💳", 70),
                route("me-credits", "/me/credits", "MyCreditsPage", "Credits", "account", "💰", 80),
                route("me-delivery-destinations", "/me/delivery-destinations", "DeliveryDestinationsPage", "Delivery", "account", "📦", 85),
                route("me-settings", "/me/settings", "MySettingsPage", "Settings", "account", "⚙️", 120),
                route("me-feedback", "/me/feedback", "MyFeedbackPage", "Feedback", "support", "💬", 100),
                route("me-notifications", "/me/notifications", "MyNotificationsPage", "Notifications", "support", "🔔", 110),
                route("me-notification-settings", "/me/notification-settings", "NotificationSettingsPage", "Notification Settings", "support", "🔔", 115),
                route("prompts", "/prompts", "PromptManagementPage", "Prompts", "main", "💬", 38),
                route("prompt-editor", "/prompts/:templateId", "PromptManagementPage", "Prompt Editor", "main", null, 39, "prompts"),
                route("effect-packs", "/effect-packs", "EffectPackEditor", "Effect Packs", "main", "✨", 40),
                // Admin layout + children
                route("admin", "/admin", "AdminLayout", "Admin", "admin", "🛡️", 100),
                route("admin-dashboard", "/admin", "AdminDashboard", "Dashboard", "admin", "📊", 10, "admin"),
                route("admin-tenants", "/admin/tenants", "TenantManagement", "Tenants", "admin", "🏢", 20, "admin"),
                route("admin-render-jobs", "/admin/render-jobs", "RenderJobManagement", "Render Jobs", "admin", "🎬", 30, "admin"),
                route("admin-delivery", "/admin/delivery", "DeliveryAdminPage", "Delivery", "admin", "📤", 35, "admin"),
                route("admin-extensions", "/admin/extensions", "ExtensionManagement", "Extensions", "admin", "🔌", 40, "admin"),
                route("admin-quota-billing", "/admin/quota-billing", "QuotaBilling", "Quota & Billing", "admin", "💰", 50, "admin"),
                route("admin-analytics", "/admin/analytics", "UserAnalytics", "Analytics", "admin", "📈", 60, "admin"),
                route("admin-notifications", "/admin/notifications", "NotificationManagement", "Notifications", "admin", "🔔", 70, "admin"),
                route("admin-notifications-overview", "/admin/notifications/overview", "NotificationAdminPage", "Notifications Overview", "admin", "🔔", 71, "admin"),
                route("admin-notification-events", "/admin/notifications/events", "NotificationEventDefinitionPage", "Notification Events", "admin", "🔔", 72, "admin"),
                route("admin-notification-deliveries", "/admin/notifications/deliveries", "NotificationDeliveryLogPage", "Notification Deliveries", "admin", "🔔", 73, "admin"),
                route("admin-audit", "/admin/audit", "AuditCompliance", "Audit & Outbox", "admin", "📋", 80, "admin"),
                route("admin-audit-log", "/admin/audit-log", "AuditLogPage", "Audit Log", "admin", "📋", 81, "admin"),
                route("admin-config", "/admin/config", "ConfigManagement", "Config", "admin", "⚙️", 90, "admin"),
                route("admin-feature-flags", "/admin/feature-flags", "FeatureFlags", "Feature Flags", "admin", "🚩", 100, "admin"),
                route("admin-feature-flag-mgmt", "/admin/feature-flags/manage", "FeatureFlagManagementPage", "Feature Flag Mgmt", "admin", "🚩", 101, "admin"),
                route("admin-policies", "/admin/policies", "PolicyManagementPage", "Policies", "admin", "📜", 102, "admin"),
                route("admin-routes", "/admin/routes", "RouteManagementPage", "Route Management", "admin", "🔀", 110, "admin"),
                route("admin-monitoring", "/admin/monitoring", "MonitoringFeedbackPage", "Monitoring", "admin", "📡", 112, "admin"),
                route("admin-feedback", "/admin/feedback", "FeedbackAdminPage", "Feedback", "admin", "💬", 113, "admin"),
                route("admin-nlq-datasets", "/admin/analytics/datasets", "DatasetCatalogPage", "NLQ Datasets", "admin", "📊", 114, "admin"),
                route("admin-nlq-query-audit", "/admin/analytics/query-audit", "QueryAuditPage", "NLQ Query Audit", "admin", "📊", 115, "admin"),
                route("admin-entitlement-bundles", "/admin/entitlements/bundles", "EntitlementBundleList", "Entitlement Bundles", "admin", "🎁", 120, "admin"),
                route("admin-billing-plans", "/admin/billing/plans", "BillingPlanManagementPage", "Billing Plans", "admin", "💳", 130, "admin")
        );
    }

    private static FrontendRouteDefinition route(String key, String path, String component, String title,
                                                 String group, String icon, int order) {
        return route(key, path, component, title, group, icon, order, null);
    }

    private static FrontendRouteDefinition route(String key, String path, String component, String title,
                                                 String group, String icon, int order, String parent) {
        boolean admin = "admin".equals(group);
        var permissions = switch (key) {
            case "admin-tenants" -> List.of("tenant:read");
            case "admin-quota-billing" -> List.of("billing:read");
            case "admin-audit" -> List.of("audit:read");
            case "admin-config", "admin-feature-flags" -> List.of("config:read");
            case "admin-routes" -> List.of("config:read", "config:write");
            default -> List.<String>of();
        };
        return new FrontendRouteDefinition(key, path, component, title, null, group, icon, order, parent,
                permissions, admin ? List.of("ADMIN", "TENANT_ADMIN") : List.of(),
                List.of(), null, List.of(), admin ? List.of("WEB", "ADMIN") : List.of(),
                true, true, null, null, List.of());
    }
}
