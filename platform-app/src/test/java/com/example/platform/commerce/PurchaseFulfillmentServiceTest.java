package com.example.platform.commerce;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.platform.billing.app.BillingLedgerService;
import com.example.platform.billing.app.CreditWalletService;
import com.example.platform.billing.app.SubscriptionBillingService;
import com.example.platform.commerce.domain.*;
import com.example.platform.shared.commercial.Money;
import com.example.platform.commerce.app.PurchaseFulfillmentCommand;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.entitlement.domain.EntitlementGrantCommand;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PurchaseFulfillmentServiceTest {

    @Test
    void baseSubscriptionUsesCanonicalOrganizationGrantInsteadOfTierCapabilityMutation() {
        SubscriptionBillingService subscriptions = mock(SubscriptionBillingService.class);
        EntitlementService entitlements = mock(EntitlementService.class);
        PurchaseFulfillmentService service = new PurchaseFulfillmentService(
                subscriptions, mock(CreditWalletService.class), mock(BillingLedgerService.class),
                entitlements);

        var offering = mock(CommercialOffering.class);
        when(offering.productLineType()).thenReturn(ProductLineType.BASE_SUBSCRIPTION);
        when(offering.productCode()).thenReturn("pro_monthly");
        when(offering.priceSnapshot()).thenReturn(new Money(9999, "USD"));
        when(offering.subscriptionPlanReference()).thenReturn(new AuthorityReference("pro_monthly", 1));
        when(offering.entitlementBundleReference()).thenReturn(new AuthorityReference("default_features", 1));
        when(offering.quotaProfileReference()).thenReturn(new AuthorityReference("pro_quota", 1));
        service.fulfill(new PurchaseFulfillmentCommand("order-1", "tenant-1", "user-1",
                List.of(new CanonicalProduct(offering, 1)), 30, Instant.parse("2026-08-30T00:00:00Z")));

        ArgumentCaptor<EntitlementGrantCommand> grant =
                ArgumentCaptor.forClass(EntitlementGrantCommand.class);
        verify(entitlements).execute(grant.capture());
        var subscription=ArgumentCaptor.forClass(com.example.platform.billing.domain.SubscriptionCommand.class);
        verify(subscriptions).execute(subscription.capture());
        org.junit.jupiter.api.Assertions.assertEquals("ORGANIZATION",subscription.getValue().principal().principalType().name());
        org.junit.jupiter.api.Assertions.assertEquals("tenant-1",subscription.getValue().principal().principalId());
        org.junit.jupiter.api.Assertions.assertNotEquals("user-1",subscription.getValue().principal().principalId());
        org.junit.jupiter.api.Assertions.assertEquals("default_features", grant.getValue().bundleCode());
        org.junit.jupiter.api.Assertions.assertEquals("pro_quota", grant.getValue().quotaProfileCode());
        org.junit.jupiter.api.Assertions.assertEquals("purchase:order-1:base-entitlement", grant.getValue().idempotencyKey());
        org.junit.jupiter.api.Assertions.assertEquals(Instant.parse("2026-09-29T00:00:00Z"), grant.getValue().expiresAt());
        org.junit.jupiter.api.Assertions.assertEquals("ORGANIZATION",
                grant.getValue().principal().principalType().name());
    }

    @Test void creditQuantitiesUseOneOrderKeyAndTheirOwnCurrency() {
        var wallets = mock(CreditWalletService.class);
        var wallet = mock(com.example.platform.billing.domain.CreditWallet.class);
        var ledger = mock(BillingLedgerService.class);
        var product = mock(CommercialOffering.class);
        when(product.productLineType()).thenReturn(ProductLineType.CREDIT_PACK);
        when(product.productCode()).thenReturn("credit");
        when(product.creditQuantityMinor()).thenReturn(20000L);
        when(product.priceSnapshot()).thenReturn(new Money(18000, "EUR"));
        when(wallets.getWalletByTenant("tenant", "buyer", "EUR")).thenReturn(wallet);
        when(wallet.walletId()).thenReturn("wallet");
        var service = new PurchaseFulfillmentService(mock(SubscriptionBillingService.class), wallets, ledger,
                mock(EntitlementService.class));
        service.fulfill(new PurchaseFulfillmentCommand("order", "tenant", "buyer",
                List.of(new CanonicalProduct(product, 2), new CanonicalProduct(product, 1)), 30, Instant.now()));
        verify(wallets).credit("tenant", "wallet", 60000, "PURCHASE", "order", "Credit pack order");
        verify(ledger).writeEntry("tenant", null, "buyer", "CHARGE", 0, "EUR", "PURCHASE", "order", "Purchase order");
    }

    @Test void unsupportedSeatAllocationCannotWriteATenantAsWorkspaceOrClaimSuccess() {
        var subscriptions=mock(SubscriptionBillingService.class);var wallets=mock(CreditWalletService.class);var ledger=mock(BillingLedgerService.class);
        var entitlements=mock(EntitlementService.class);var pools=mock(com.example.platform.entitlement.app.WorkspaceEntitlementPoolService.class);
        var service = new PurchaseFulfillmentService(subscriptions, wallets, ledger, entitlements);
        var seats = mock(CommercialOffering.class);
        when(seats.productLineType()).thenReturn(ProductLineType.SEAT_PACK);
        when(seats.seatQuantity()).thenReturn(1);
        when(seats.seatFeatureKey()).thenReturn("render.minutes");
        when(seats.priceSnapshot()).thenReturn(new Money(1999, "USD"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.fulfill(new PurchaseFulfillmentCommand("seat-order", "tenant", "purchaser",
                        List.of(new CanonicalProduct(seats, 1)), 30, Instant.now())));
        org.mockito.Mockito.verifyNoInteractions(subscriptions,wallets,ledger,entitlements,pools);
    }
}
