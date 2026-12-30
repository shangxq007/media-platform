package com.example.platform.commerce;

import com.example.platform.billing.app.BillingLedgerService;
import com.example.platform.billing.app.CreditWalletService;
import com.example.platform.billing.app.SubscriptionBillingService;
import com.example.platform.billing.domain.BillingLedgerEntry;
import com.example.platform.billing.domain.SubscriptionCommand;
import com.example.platform.billing.domain.SubscriptionCommandType;
import com.example.platform.billing.domain.SubscriptionContractRole;
import com.example.platform.commerce.app.PurchaseFulfillmentCommand;
import com.example.platform.commerce.app.PurchaseFulfillmentPort;
import com.example.platform.commerce.domain.CommercialOffering;
import com.example.platform.commerce.domain.ProductLineType;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.entitlement.domain.EntitlementCommandType;
import com.example.platform.entitlement.domain.EntitlementGrantCommand;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Only the existing order transaction may settle a historical purchase. */
@Service
public class PurchaseFulfillmentService implements PurchaseFulfillmentPort {
    private final SubscriptionBillingService subscriptions;
    private final CreditWalletService wallets;
    private final BillingLedgerService ledger;
    private final EntitlementService entitlements;

    public PurchaseFulfillmentService(SubscriptionBillingService subscriptions, CreditWalletService wallets,
                                      BillingLedgerService ledger, EntitlementService entitlements) {
        this.subscriptions = subscriptions;
        this.wallets = wallets;
        this.ledger = ledger;
        this.entitlements = entitlements;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void fulfill(PurchaseFulfillmentCommand command) {
        var first = command.products().getFirst().offering();
        String currency = first.priceSnapshot().currency();
        long credits = 0;
        CommercialOffering subscription = null;
        for (var product : command.products()) {
            var item = product.offering();
            if (!currency.equals(item.priceSnapshot().currency())) {
                throw new IllegalStateException("Mixed purchase currencies");
            }
            switch (item.productLineType()) {
                case SEAT_PACK -> throw new IllegalArgumentException(
                        "Seat-pack allocation requires an explicit supported Workspace allocation contract");
                case CREDIT_PACK -> {
                    if (item.creditQuantityMinor() == null || item.creditQuantityMinor() <= 0) {
                        throw new IllegalArgumentException("Positive credit quantity required");
                    }
                    credits = Math.addExact(credits, Math.multiplyExact(item.creditQuantityMinor(), product.quantity()));
                }
                case BASE_SUBSCRIPTION, ADD_ON_SUBSCRIPTION -> {
                    // The original order has one contract ID. Do not replace one obligation with another.
                    if (subscription != null || product.quantity() != 1 || item.subscriptionPlanReference() == null) {
                        throw new IllegalStateException("Unresolved historical subscription terms");
                    }
                    subscription = item;
                }
            }
        }
        String description = command.products().size() == 1
                ? first.productCode() + " (" + first.productLineType() + ")" : command.orderId();
        if (subscription != null) subscribe(command, subscription);
        if (credits > 0) {
            var wallet = wallets.getWalletByTenant(command.tenantId(), command.userId(), currency);
            if (wallet == null) {
                wallet = wallets.createWallet(command.tenantId(), null, command.userId(), currency);
            }
            wallets.credit(command.tenantId(), wallet.walletId(), credits, "PURCHASE", command.orderId(),
                    "Credit pack " + (command.products().size() == 1 ? first.productCode() : command.orderId()));
        }
        // This is a fulfillment marker. Captured money already belongs to the payment.
        ledger.writeEntry(command.tenantId(), null, command.userId(), BillingLedgerEntry.TYPE_CHARGE,
                0L, currency, "PURCHASE", command.orderId(), "Purchase " + description);
    }

    private void subscribe(PurchaseFulfillmentCommand command, CommercialOffering item) {
        var principal = PrincipalRef.tenantScoped(
                command.tenantId(), PrincipalType.ORGANIZATION, command.tenantId());
        boolean base = item.productLineType() == ProductLineType.BASE_SUBSCRIPTION;
        String key = "purchase:" + command.orderId() + (base ? ":base-" : ":addon-");
        // SubscriptionBillingService checks the historical plan before replacing any active contract.
        subscriptions.execute(new SubscriptionCommand(
                SubscriptionCommandType.CREATE, principal, "sub_" + command.orderId(),
                item.subscriptionPlanReference().key(), item.productCode(), command.periodDays(),
                base ? SubscriptionContractRole.BASE : SubscriptionContractRole.ADD_ON, 0,
                key + "subscription", "commerce", "confirmed purchase", "purchase-" + command.orderId(),
                command.occurredAt()));
        var bundle = item.entitlementBundleReference();
        if (bundle == null) return;
        var quota = item.quotaProfileReference();
        entitlements.execute(new EntitlementGrantCommand(
                EntitlementCommandType.GRANT, principal, "ent_" + command.orderId() + "_organization",
                bundle.key(), quota == null ? null : quota.key(), "COMMERCE_PURCHASE",
                command.orderId(), key + "entitlement", "commerce", "confirmed purchase",
                "purchase-" + command.orderId(), command.occurredAt(),
                command.occurredAt().plus(command.periodDays(), ChronoUnit.DAYS), 0));
    }
}
