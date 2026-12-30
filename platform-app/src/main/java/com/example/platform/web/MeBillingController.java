package com.example.platform.web;

import com.example.platform.billing.app.BillingLedgerService;
import com.example.platform.billing.app.CreditWalletService;
import com.example.platform.billing.app.SubscriptionBillingService;
import com.example.platform.billing.domain.CreditTransaction;
import com.example.platform.billing.domain.CreditWallet;
import com.example.platform.billing.domain.SubscriptionContract;
import com.example.platform.billing.domain.SubscriptionPlan;
import com.example.platform.entitlement.app.EntitlementPolicyService;
import com.example.platform.identity.api.workspace.WorkspaceQueries;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.web.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/billing/me")
public class MeBillingController {

    // The member endpoints have always selected the USD wallet. Fulfillment uses the order currency.
    private static final Currency MEMBER_CURRENCY = Currency.getInstance("USD");
    private final SubscriptionBillingService subscriptionBillingService;
    private final CreditWalletService creditWalletService;
    private final BillingLedgerService billingLedgerService;
    private final WorkspaceQueries workspaces;
    private final EntitlementPolicyService entitlementPolicyService;

    public MeBillingController(SubscriptionBillingService subscriptionBillingService,
                                 CreditWalletService creditWalletService,
                                 BillingLedgerService billingLedgerService,
                                 WorkspaceQueries workspaces,
                                 EntitlementPolicyService entitlementPolicyService) {
        this.subscriptionBillingService = subscriptionBillingService;
        this.creditWalletService = creditWalletService;
        this.billingLedgerService = billingLedgerService;
        this.workspaces = workspaces;
        this.entitlementPolicyService = entitlementPolicyService;
    }

    @GetMapping("/plan")
    public ResponseEntity<Map<String, Object>> getCurrentPlan(HttpServletRequest req) {
        BillingSubject subject = resolveSubject(req);
        SubscriptionContract base = subscriptionBillingService.getCurrentSubscription(
                PrincipalRef.tenantScoped(subject.tenantId(), PrincipalType.ORGANIZATION, subject.tenantId()));
        String tier = entitlementPolicyService.getTier(subject.tenantId());

        Map<String, Object> plan = new LinkedHashMap<>();
        if (base != null) {
            SubscriptionPlan billingPlan = subscriptionBillingService.getPlan(base.planKey());
            plan.put("planId", base.planKey());
            plan.put("name", billingPlan != null ? billingPlan.name() : base.planKey());
            plan.put("tier", tier);
            plan.put("description", billingPlan != null ? billingPlan.description() : "");
            plan.put("monthlyPrice", billingPlan != null ? billingPlan.basePriceMinor() / 100.0 : 0.0);
            plan.put("annualPrice", billingPlan != null ? billingPlan.basePriceMinor() * 12 / 100.0 : 0.0);
            plan.put("currency", billingPlan != null ? billingPlan.currencyCode() : "USD");
            plan.put("includedQuota", toPlanQuota(
                    subscriptionBillingService.getEffectiveIncludedQuota(PrincipalRef.tenantScoped(subject.tenantId(), PrincipalType.ORGANIZATION, subject.tenantId()))));
            plan.put("features", List.of());
            plan.put("isActive", base.isActiveAt(Instant.now()));
            plan.put("periodEndAt", base.periodEndAt());
        } else {
            plan.put("planId", "free");
            plan.put("name", "Free");
            plan.put("tier", tier);
            plan.put("description", "No active subscription");
            plan.put("monthlyPrice", 0.0);
            plan.put("annualPrice", 0.0);
            plan.put("currency", "USD");
            plan.put("includedQuota", Map.of());
            plan.put("features", List.of());
            plan.put("isActive", "FREE".equalsIgnoreCase(tier));
        }
        return ResponseEntity.ok(plan);
    }

    @GetMapping("/subscriptions")
    public ResponseEntity<List<Map<String, Object>>> listSubscriptions(HttpServletRequest req) {
        BillingSubject subject = resolveSubject(req);
        List<Map<String, Object>> items = subscriptionBillingService
                .listActiveSubscriptions(PrincipalRef.tenantScoped(
                        subject.tenantId(), PrincipalType.ORGANIZATION, subject.tenantId())).stream()
                .map(this::subscriptionToMap)
                .toList();
        return ResponseEntity.ok(items);
    }

    @GetMapping("/effective-quota")
    public ResponseEntity<Map<String, Long>> effectiveQuota(HttpServletRequest req) {
        BillingSubject subject = resolveSubject(req);
        return ResponseEntity.ok(subscriptionBillingService.getEffectiveIncludedQuota(
                PrincipalRef.tenantScoped(subject.tenantId(), PrincipalType.ORGANIZATION, subject.tenantId())));
    }

    @GetMapping("/credits")
    public ResponseEntity<Map<String, Object>> getCredits(HttpServletRequest req) {
        BillingSubject subject = resolveSubject(req);
        CreditWallet wallet = creditWalletService.getWalletByTenant(
                subject.tenantId(), subject.userId(), MEMBER_CURRENCY.getCurrencyCode());
        if (wallet == null) {
            return ResponseEntity.ok(Map.of(
                    "walletId", "",
                    "balanceMinor", 0,
                    "balance", walletAmount(0),
                    "currency", MEMBER_CURRENCY.getCurrencyCode(),
                    "status", "NONE"));
        }
        return ResponseEntity.ok(Map.of(
                "walletId", wallet.walletId(),
                "balanceMinor", wallet.balanceMinor(),
                "balance", walletAmount(wallet.balanceMinor()),
                "currency", wallet.currencyCode(),
                "status", wallet.status()));
    }

    @GetMapping("/credits/transactions")
    @Operation(description = "Authenticated wallet. Each parameter accepts one unsigned decimal integer only. "
            + "Missing values use defaults. Empty, repeated or invalid values return 400. Total is computed before paging.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "OK", useReturnTypeSchema = true),
                    @ApiResponse(responseCode = "400", description = "COMMON-400-001 Invalid request",
                            content = @Content(mediaType = "application/problem+json", schema = @Schema(type = "object"))),
                    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content),
                    @ApiResponse(responseCode = "403", description = "Scope denied", content = @Content)
            }, parameters = {
            @Parameter(name = "page", in = ParameterIn.QUERY,
                    schema = @Schema(type = "integer", format = "int32", minimum = "0", maximum = "2147483647", defaultValue = "0")),
            @Parameter(name = "size", in = ParameterIn.QUERY,
                    schema = @Schema(type = "integer", format = "int32", minimum = "1", maximum = "200", defaultValue = "20"))
    })
    public ResponseEntity<Map<String, Object>> creditTransactions(HttpServletRequest req) {
        BillingSubject subject = resolveSubject(req);
        int page = pageParameter(req, "page", 0, 0, Integer.MAX_VALUE);
        int size = pageParameter(req, "size", 20, 1, 200);
        CreditWallet wallet = creditWalletService.getWalletByTenant(
                subject.tenantId(), subject.userId(), MEMBER_CURRENCY.getCurrencyCode());
        List<CreditTransaction> all = wallet == null ? List.of()
                : creditWalletService.getTransactions(subject.tenantId(), wallet.walletId());
        var txns = page(all, page, size).stream().map(MeBillingController::transactionToMap).toList();
        return ResponseEntity.ok(Map.of("transactions", txns, "total", all.size(), "page", page, "size", size));
    }

    private static <T> List<T> page(List<T> rows, int page, int size) {
        int start = (int) Math.min((long) page * size, rows.size());
        return rows.subList(start, start + Math.min(size, rows.size() - start));
    }

    // Servlet values distinguish an omitted parameter from an empty or repeated one.
    private static int pageParameter(HttpServletRequest req, String name, int fallback, int min, int max) {
        String[] values = req.getParameterValues(name);
        if (values == null) return fallback;
        if (values.length == 1 && values[0].matches("[0-9]+")) {
            try {
                int value = Integer.parseInt(values[0]);
                if (value >= min && value <= max) return value;
            } catch (NumberFormatException overflow) {
                // Use the same client error for values outside int32.
            }
        }
        throw new IllegalArgumentException(name + " must be a single integer from " + min + " to " + max);
    }

    @GetMapping("/history")
    @Operation(description = "Only the current member's ledger entries in the tenant and accessible workspaces. "
            + "Total excludes hidden entries. Empty, repeated or invalid page and size values return 400.",
            parameters = {
            @Parameter(name = "page", in = ParameterIn.QUERY,
                    schema = @Schema(type = "integer", format = "int32", minimum = "0", maximum = "2147483647", defaultValue = "0")),
            @Parameter(name = "size", in = ParameterIn.QUERY,
                    schema = @Schema(type = "integer", format = "int32", minimum = "1", maximum = "200", defaultValue = "20"))
    })
    public ResponseEntity<Map<String, Object>> billingHistory(HttpServletRequest req) {
        BillingSubject subject = resolveSubject(req);
        int page = pageParameter(req, "page", 0, 0, Integer.MAX_VALUE);
        int size = pageParameter(req, "size", 20, 1, 200);
        var readable = workspaces.listWorkspacesForUser(subject.userId()).stream()
                .filter(workspace -> subject.tenantId().equals(workspace.tenantId()))
                .map(workspace -> workspace.id()).collect(java.util.stream.Collectors.toSet());
        var all = billingLedgerService.personalHistory(subject.tenantId(), subject.userId(), readable);
        var entries = page(all, page, size).stream()
                .map(entry -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("entryId", entry.entryId());
                    row.put("type", entry.entryType());
                    row.put("amountMinor", entry.amountMinor());
                    int digits = Currency.getInstance(entry.currencyCode()).getDefaultFractionDigits();
                    if (digits >= 0) row.put("amount", BigDecimal.valueOf(entry.amountMinor(), digits));
                    row.put("currency", entry.currencyCode());
                    // The ledger posting is complete. Payment and refund outcomes have separate owners.
                    row.put("status", "COMPLETED");
                    row.put("description", entry.description());
                    row.put("createdAt", entry.createdAt().toString());
                    return row;
                })
                .toList();
        return ResponseEntity.ok(Map.of("entries", entries, "total", all.size(), "page", page, "size", size));
    }

    private Map<String, Object> subscriptionToMap(SubscriptionContract contract) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("contractId", contract.contractId());
        map.put("planKey", contract.planKey());
        map.put("productCode", contract.productCode());
        map.put("contractRole", contract.contractRole().name());
        map.put("lifecycleState", contract.lifecycleState());
        map.put("periodStartAt", contract.periodStartAt());
        map.put("periodEndAt", contract.periodEndAt());
        map.put("basePriceMinor", contract.basePriceMinor());
        map.put("includedQuota", contract.includedQuota());
        return map;
    }

    private static BigDecimal walletAmount(long minor) {
        return BigDecimal.valueOf(minor, MEMBER_CURRENCY.getDefaultFractionDigits());
    }

    private static Map<String, Object> transactionToMap(CreditTransaction txn) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("transactionId", txn.transactionId());
        map.put("walletId", txn.walletId());
        map.put("type", txn.transactionType());
        map.put("amount", walletAmount(txn.amountMinor()));
        map.put("balanceAfter", walletAmount(txn.balanceAfterMinor()));
        map.put("description", txn.description());
        map.put("referenceId", txn.referenceId());
        map.put("createdAt", txn.createdAt().toString());
        return map;
    }

    private static Map<String, Object> toPlanQuota(Map<String, Long> meters) {
        Map<String, Object> quota = new LinkedHashMap<>();
        quota.put("renderMinutes", meters.getOrDefault("render.minutes", 0L));
        quota.put("apiCalls", meters.getOrDefault("api.calls", 0L));
        quota.put("storageGb", meters.getOrDefault("storage.gb", 0L));
        quota.put("exports", meters.getOrDefault("exports", 0L));
        return quota;
    }

    private BillingSubject resolveSubject(HttpServletRequest req) {
        // Both interactive authentication filters bind the verified tenant membership here.
        String userId = (String) req.getAttribute("jwt.subject");
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("User identity is required");
        }

        String tenantId = TenantContext.get();
        String authenticatedTenant = (String) req.getAttribute("jwt.tenantId");
        if (tenantId == null || tenantId.isBlank()) {
            tenantId = authenticatedTenant;
        } else if (authenticatedTenant != null && !tenantId.equals(authenticatedTenant)) {
            throw new com.example.platform.shared.web.PlatformException(
                    com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION, "Tenant mismatch");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("Tenant context is required");
        }

        return new BillingSubject(tenantId, userId);
    }

    private record BillingSubject(String tenantId, String userId) {}
}
