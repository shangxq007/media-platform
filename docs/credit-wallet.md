# Credit wallet retirement

## Overview

Members can upload and render with an active membership, the required grants and sufficient quota. The API no longer exposes balances, wallet transactions, plan upgrades or personal sales history. [HTTP authorization tests](../platform-app/src/test/java/com/example/platform/component/authentication/EnabledAdminSecurityTest.java) cover retired routes and restrict technical usage reads to administrators.

## Wallet lifecycle

No customer wallet obligations remain. Applied database migrations retain the original table definitions. The [wallet architecture check](../billing-module/src/test/java/com/example/platform/billing/architecture/I5CreditWalletRenderShadowArchitectureTest.java) checks for production writes and ensures rendering has no wallet implementation.

## Distinguishing quota from wallet charges

Trace the authenticated principal, period and original operation key through [QuotaUsageAuthority](../entitlement-module/src/main/java/com/example/platform/entitlement/app/QuotaUsageAuthority.java). Check [cost reservations](billing-access/05-cost-control.md#cost-reservation) separately by render job ID. A metered observation records consumption and confers no access rights.
