# Credit Wallet

## Overview

For a missing balance, start with [MeBillingController](../platform-app/src/main/java/com/example/platform/web/MeBillingController.java). Both member endpoints use the authenticated tenant and member, then read that user's tenant-scoped USD wallet. A workspace wallet or a different currency will not appear in this view. Verify the principal before investigating an apparent loss of funds.

| Request | What to check |
|---|---|
| `GET /api/billing/me/credits` | `getCredits` returns the balance in minor units, the decimal amount and currency. A missing wallet returns status `NONE` and zero. |
| `GET /api/billing/me/credits/transactions` | `creditTransactions` validates paging before lookup. An empty page can have a positive total. Rows follow creation time and transaction ID. |
| `GET /api/billing/me/history` | `billingHistory` reads the member's ledger in the current tenant and readable workspaces. A completed entry proves posting only. Verify payment or refund status separately. |

Read amounts from the original currency and minor units. The server emits the decimal USD fields without a floating-point conversion. A client using binary floating point can still lose precision. See [MeBillingControllerTenantTest](../platform-app/src/test/java/com/example/platform/web/MeBillingControllerTenantTest.java) for exact serialization, empty wallets, scope denial and the retired top-up route.

## Wallet lifecycle

[CreditWalletService](../billing-module/src/main/java/com/example/platform/billing/app/CreditWalletService.java) owns durable wallet commands. For outstanding confirmed orders, [PurchaseFulfillmentService](../platform-app/src/main/java/com/example/platform/commerce/PurchaseFulfillmentService.java) selects the order currency and credits the original member. The member endpoints offer no purchase, top-up or plan upgrade action.

Follow `execute` with the original [CreditWalletCommand](../billing-module/src/main/java/com/example/platform/billing/domain/CreditWalletCommand.java). Check the principal including workspace, wallet, expected version, reference, idempotency key and fingerprint. The service checks a previous receipt before the current wallet version. An exact replay returns the recorded result, which can differ from today's balance. A conflicting payload or owner is rejected. Never generate another key to investigate an uncertain outcome.

| Command | Balance and hold |
|---|---|
| `CREATE` | Creates a zero-balance wallet with the requested currency. |
| `CREDIT` | Increases the balance. |
| `DEBIT` | Deducts from the balance only if sufficient funds remain after active holds. |
| `RESERVE` | Places a hold on available funds without changing the posted balance. |
| `FINALIZE` | Closes the active hold and deducts the actual amount up to its limit. |
| `RELEASE` | Closes the active hold without a debit. |

[CreditWalletJdbcRepository](../billing-module/src/main/java/com/example/platform/billing/infrastructure/CreditWalletJdbcRepository.java) stores the wallet, reservations, transactions and command receipts in PostgreSQL. For a failed finish, compare the active hold, unchanged version and transaction history. [CreditWalletAuthorityPostgresTest](../billing-module/src/test/java/com/example/platform/billing/app/CreditWalletAuthorityPostgresTest.java) covers concurrent spending, service reinitialization, conflicting replay, denial and rollback. [CreditWalletPrincipalScopeTest](../billing-module/src/test/java/com/example/platform/billing/app/CreditWalletPrincipalScopeTest.java) covers workspace mismatch.

## Distinguishing quota from wallet charges

Follow `artifact.source.upload` in [SourceMediaUploadController](../platform-app/src/main/java/com/example/platform/web/artifact/SourceMediaUploadController.java) and `render.job.create` in [GraphRenderLifecycleService](../render-module/src/main/java/com/example/platform/render/app/GraphRenderLifecycleService.java) to check quota consumption. Count a wallet debit only when the corresponding durable wallet transaction exists. A render, prompt execution, plugin invocation or cost estimate alone cannot establish a debit.

See the [developer guide](architecture/current/current-module-status.md#10-用量成本与商业功能) for related ownership and tests.
