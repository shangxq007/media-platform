# Operational usage and cost reconciliation

## Usage metering

[UsageMeteringService](../../billing-module/src/main/java/com/example/platform/billing/app/UsageMeteringService.java) transforms a runtime observation with a metering rule. [BillableUsage](../../billing-module/src/main/java/com/example/platform/billing/usage/BillableUsage.java) preserves the observation ID, source quantity, transformed quantity, unit and rule version. Compare these fields before investigating a discrepancy. Administrators can filter the authenticated tenant’s usage by meter with [listUsage](../../billing-module/src/main/java/com/example/platform/billing/api/UsageBillingController.java).

## Reconciliation

[ReconciliationService](../../billing-module/src/main/java/com/example/platform/billing/app/ReconciliationService.java) compares imported provider costs with cost ledger entries. Its runs, entries and differences are held in memory. Use the original provider observation and job receipts to investigate a restart. See [cost control](05-cost-control.md) for the separate reservation lifecycle.

## Retired sales paths

The application no longer quotes paid plans, rates usage for sale, manages paid subscriptions or issues customer invoices. [Wallet retirement](../credit-wallet.md) explains how to trace a quota issue without a purchase.
