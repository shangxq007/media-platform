package com.example.platform.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.billing.app.BillingLedgerService;
import com.example.platform.billing.app.CreditWalletService;
import com.example.platform.billing.app.SubscriptionBillingService;
import com.example.platform.entitlement.app.EntitlementPolicyService;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.web.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class MeBillingControllerTenantTest {

    @Mock
    private SubscriptionBillingService subscriptionBillingService;

    @Mock
    private CreditWalletService creditWalletService;

    @Mock
    private BillingLedgerService billingLedgerService;

    @Mock
    private EntitlementPolicyService entitlementPolicyService;

    @Mock
    private com.example.platform.identity.api.workspace.WorkspaceQueries workspaces;

    private MeBillingController controller;

    @BeforeEach
    void setUp() {
        controller = new MeBillingController(subscriptionBillingService, creditWalletService,
                billingLedgerService, workspaces, entitlementPolicyService);
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void resolveSubjectUsesTenantContext() {
        TenantContext.set("tenant-a");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "user-1");
        request.setAttribute("jwt.tenantId", "tenant-a");
        PrincipalRef principal = PrincipalRef.tenantScoped("tenant-a", PrincipalType.ORGANIZATION, "tenant-a");

        when(subscriptionBillingService.getCurrentSubscription(principal)).thenReturn(null);
        when(entitlementPolicyService.getTier("tenant-a")).thenReturn("FREE");

        var response = controller.getCurrentPlan(request);

        assertTrue(response.getStatusCode().is2xxSuccessful());
        verify(subscriptionBillingService).getCurrentSubscription(principal);
        verify(subscriptionBillingService, never()).getCurrentSubscription(
                PrincipalRef.tenantScoped("tenant-1", PrincipalType.ORGANIZATION, "tenant-1"));
    }

    @Test
    void resolveSubjectUsesJwtTenantIdWhenTenantContextNull() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "user-1");
        request.setAttribute("jwt.tenantId", "tenant-b");
        PrincipalRef principal = PrincipalRef.tenantScoped("tenant-b", PrincipalType.ORGANIZATION, "tenant-b");

        when(subscriptionBillingService.getCurrentSubscription(principal)).thenReturn(null);
        when(entitlementPolicyService.getTier("tenant-b")).thenReturn("FREE");

        var response = controller.getCurrentPlan(request);

        assertTrue(response.getStatusCode().is2xxSuccessful());
        verify(subscriptionBillingService).getCurrentSubscription(principal);
    }

    @Test
    void resolveSubjectThrowsWithoutAnyTenant() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "user-1");

        assertThrows(IllegalArgumentException.class,
                () -> controller.getCurrentPlan(request));
    }

    @Test
    void resolveSubjectThrowsWithoutIdentityAndTenant() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThrows(IllegalArgumentException.class,
                () -> controller.getCurrentPlan(request));
    }

    @Test
    void resolveSubjectDoesNotFallbackToTenant1() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "user-1");

        assertThrows(IllegalArgumentException.class,
                () -> controller.getCurrentPlan(request));

        verify(subscriptionBillingService, never()).getCurrentSubscription(
                PrincipalRef.tenantScoped("tenant-1", PrincipalType.ORGANIZATION, "tenant-1"));
    }

    @Test
    void resolveSubjectIgnoresFakeTenantIdParameter() {
        TenantContext.set("real-tenant");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "user-1");
        request.setAttribute("jwt.tenantId", "real-tenant");
        request.setParameter("tenantId", "fake-tenant");
        PrincipalRef principal = PrincipalRef.tenantScoped("real-tenant", PrincipalType.ORGANIZATION, "real-tenant");

        when(subscriptionBillingService.getCurrentSubscription(principal)).thenReturn(null);
        when(entitlementPolicyService.getTier("real-tenant")).thenReturn("FREE");

        var response = controller.getCurrentPlan(request);

        assertTrue(response.getStatusCode().is2xxSuccessful());
        verify(subscriptionBillingService).getCurrentSubscription(principal);
        verify(subscriptionBillingService, never()).getCurrentSubscription(
                PrincipalRef.tenantScoped("fake-tenant", PrincipalType.ORGANIZATION, "fake-tenant"));
    }

    @Test
    void validatesTheTransactionPageBeforeCheckingForAnEmptyWallet() {
        TenantContext.set("t");
        for (String[] values : new String[][]{{"page", ""}, {"page", "1.2"}, {"page", "-1"},
                {"page", "2147483648"}, {"size", "0"}, {"size", "201"}, {"size", "x"}}) {
            var req = new MockHttpServletRequest();
            req.setAttribute("jwt.subject", "u");
            req.addParameter(values[0], values[1]);
            assertThrows(IllegalArgumentException.class, () -> controller.creditTransactions(req));
            assertThrows(IllegalArgumentException.class, () -> controller.billingHistory(req));
        }
        var duplicate = new MockHttpServletRequest();
        duplicate.setAttribute("jwt.subject", "u");
        duplicate.addParameter("size", "1", "2");
        assertThrows(IllegalArgumentException.class, () -> controller.creditTransactions(duplicate));
        assertThrows(IllegalArgumentException.class, () -> controller.billingHistory(duplicate));
        verifyNoInteractions(creditWalletService, billingLedgerService, workspaces);
    }

    @Test
    void personalWalletAndHistorySerializeEveryCentWithoutRounding() throws Exception {
        TenantContext.set("t");
        var request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "u");
        var principal = PrincipalRef.tenantScoped("t", PrincipalType.USER, "u");
        long cents = 9_007_199_254_740_993L;
        var balance = new com.example.platform.shared.commercial.Money(cents, "USD");
        var wallet = new com.example.platform.billing.domain.CreditWallet(
                "w", principal, balance, "ACTIVE", 2, Instant.EPOCH, Instant.EPOCH);
        var txn = new com.example.platform.billing.domain.CreditTransaction(
                "tx", "t", "w", null, "CREDIT", balance, balance, "PURCHASE", "o", "credit",
                "key", "fingerprint", Instant.EPOCH);
        when(creditWalletService.getWalletByTenant("t", "u", "USD")).thenReturn(wallet);
        when(creditWalletService.getTransactions("t", "w")).thenReturn(List.of(txn));
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        var summary = json.readTree(json.writeValueAsBytes(controller.getCredits(request).getBody()));
        assertEquals(cents, summary.required("balanceMinor").longValue());
        assertEquals("USD", summary.required("currency").asText());
        var expected = new java.math.BigDecimal("90071992547409.93");
        assertEquals(expected, summary.required("balance").decimalValue());
        var statement = json.readTree(json.writeValueAsBytes(controller.creditTransactions(request).getBody()));
        var row = statement.at("/transactions/0");
        assertEquals(expected, row.required("amount").decimalValue());
        assertEquals(expected, row.required("balanceAfter").decimalValue());
        verify(creditWalletService, times(2)).getWalletByTenant("t", "u", "USD");
    }

    @Test
    void noMemberWalletReturnsZeroWithoutReadingAnyTransactions() {
        TenantContext.set("t");
        var request = new MockHttpServletRequest();
        request.setAttribute("jwt.subject", "u");
        assertEquals(java.util.Map.of("walletId", "", "balanceMinor", 0,
                "balance", new java.math.BigDecimal("0.00"), "currency", "USD", "status", "NONE"),
                controller.getCredits(request).getBody());
        assertEquals(List.of(), controller.creditTransactions(request).getBody().get("transactions"));
        verify(creditWalletService, never()).getTransactions(anyString(), anyString());
    }

    @Test
    void aLargeOffsetCannotWrapAndTotalIsIndependentOfTheRequestedPage() {
        TenantContext.set("t");
        var req = new MockHttpServletRequest();
        req.setAttribute("jwt.subject", "u");
        req.addParameter("page", "2147483647");
        var wallet = mock(com.example.platform.billing.domain.CreditWallet.class);
        when(wallet.walletId()).thenReturn("w");
        when(creditWalletService.getWalletByTenant("t", "u", "USD")).thenReturn(wallet);
        when(creditWalletService.getTransactions("t", "w"))
                .thenReturn(List.of(mock(com.example.platform.billing.domain.CreditTransaction.class)));
        assertEquals(java.util.Map.of("transactions", List.of(), "total", 1,
                "page", Integer.MAX_VALUE, "size", 20), controller.creditTransactions(req).getBody());
    }

    @Test
    void historyChecksBothScopesBeforePagingAndNeverFallsBackToAnAuthenticationName() {
        TenantContext.set("t");
        var req = new MockHttpServletRequest();
        SecurityContextHolder.getContext().setAuthentication(
                org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                        .authenticated("u", null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> controller.billingHistory(req));
        req.setAttribute("jwt.subject", "u");
        req.setAttribute("jwt.tenantId", "other");
        assertThrows(com.example.platform.shared.web.PlatformException.class, () -> controller.billingHistory(req));
        verifyNoInteractions(workspaces, billingLedgerService);
        req.setAttribute("jwt.tenantId", "t");
        req.addParameter("page", "2147483647");
        when(workspaces.listWorkspacesForUser("u")).thenReturn(List.of(
                new com.example.platform.identity.api.workspace.WorkspaceResponse(
                        "ws", "t", "visible", null, null, "ACTIVE", Instant.EPOCH, Instant.EPOCH)));
        when(billingLedgerService.personalHistory("t", "u", java.util.Set.of("ws")))
                .thenReturn(List.of(mock(com.example.platform.billing.domain.BillingLedgerEntry.class)));
        assertEquals(java.util.Map.of("entries", List.of(), "total", 1, "page", Integer.MAX_VALUE, "size", 20),
                controller.billingHistory(req).getBody());
        verify(billingLedgerService, never()).getLedger(anyString());
    }

    @Test void retiredTopUpUpgradeAndPlaceholderInvoicesHaveNoHandlerOrWalletEffect() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/billing/me/credits/topup").contentType("application/json").content("{\"amountMinor\":500}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        for (String path : List.of("/upgrades", "/invoices", "/invoices/unknown")) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/billing/me" + path))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        }
        verifyNoInteractions(creditWalletService, billingLedgerService, subscriptionBillingService, entitlementPolicyService);
    }
}
