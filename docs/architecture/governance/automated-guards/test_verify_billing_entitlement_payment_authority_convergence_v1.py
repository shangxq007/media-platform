#!/usr/bin/env python3
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True

GUARD_PATH = Path(__file__).with_name(
    "verify-billing-entitlement-payment-authority-convergence-v1.py"
)
SPEC = importlib.util.spec_from_file_location("h5_i9_guard", GUARD_PATH)
assert SPEC is not None and SPEC.loader is not None
guard = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(guard)


class ImplementationGuardMutationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.files = guard.load_production_sources(guard.REPO)
        errors, _ = guard.validate_implementation(cls.files)
        if errors:
            raise AssertionError("repository fixture must be guard-clean: " + "; ".join(errors))

    def assert_mutation_rejected(self, path: str, source: str, code: str) -> None:
        mutated = dict(self.files)
        mutated[path] = source
        errors, _ = guard.validate_implementation(mutated)
        self.assertTrue(any(code in error for error in errors), errors)

    def test_historical_catalog_rejects_writes_even_at_the_old_owner(self) -> None:
        tables = {"commerce_product", "commercial_offering", "provider_product_mapping", "product_catalog_command"}
        self.assertEqual(tables, set(guard.READ_ONLY_CATALOG))
        self.assertIn(guard.CATALOG_READER, guard.RETIRED_JAVA_SHADOW_PATHS)
        for table in tables:
            self.assertIsNone(guard.TABLE_WRITERS[table])
            for mutation in (f'UPDATE "commerce"."{table}" SET version = 1',
                             f"TRUNCATE TABLE commerce.{table}",
                             f"dsl.deleteFrom(Tables.{table.upper()})"):
                with self.subTest(table=table, mutation=mutation):
                    writers, _ = guard._writers({guard.CATALOG_READER: mutation})
                    self.assertEqual({guard.CATALOG_READER}, writers[table])
        self.assert_mutation_rejected(
            "applications/platform-app/src/main/java/example/UnexpectedCatalog.java",
            'class X { void write() { dsl.insertInto(Tables.COMMERCIAL_OFFERING); } }',
            "WRITER_commercial_offering",
        )

    def test_subscription_plan_is_read_only_even_for_the_contract_writer(self) -> None:
        owner = guard.RETIRED_CONTRACT_WRITER
        self.assertIsNone(guard.TABLE_WRITERS["subscription_plan"])
        for operation in ('UPDATE "billing"."subscription_plan" SET status = ?',
                          'MERGE INTO billing.subscription_plan USING source',
                          'TRUNCATE TABLE billing.subscription_plan',
                          'dsl.deleteFrom(Tables.SUBSCRIPTION_PLAN)'):
            with self.subTest(operation=operation):
                writers, _ = guard._writers({owner: operation})
                self.assertEqual({owner}, writers["subscription_plan"])
        self.assert_mutation_rejected(
            owner, '\nclass X { void write() { dsl.insertInto(Tables.SUBSCRIPTION_PLAN); } }',
            "WRITER_subscription_plan",
        )

    def test_retired_sales_tables_reject_sql_and_dsl_writes(self) -> None:
        tables = (
            "subscription_contract", "subscription_command", "pricing_rule", "custom_pricing_rule",
            "discount_policy", "rated_usage_record", "billing_invoice", "billing_invoice_command",
            "invoice_line_item", "billing_ledger_entry", "credit_wallet", "credit_transaction",
            "credit_reservation", "credit_wallet_command", "payment_transaction", "payment_command",
            "provider_webhook_receipt", "payment_refund", "payment_outbox",
        )
        path = "applications/platform-app/src/main/java/example/UnexpectedWriter.java"
        for table in tables:
            self.assertIsNone(guard.TABLE_WRITERS[table])
            for operation in (f"UPDATE {table} SET version = 2", f"dsl.insertInto(Tables.{table.upper()})"):
                with self.subTest(table=table, operation=operation):
                    writers, _ = guard._writers({path: operation})
                    self.assertEqual({path}, writers[table])

    def test_added_quota_writer_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "modules/rendering/render-module/src/main/java/example/InjectedQuotaWriter.java",
            "class InjectedQuotaWriter { void write() { dsl.insertInto(QUOTA_USAGE); } }",
            "WRITER_quota_usage",
        )

    def test_canonical_money_float_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "modules/operations/billing-module/src/main/java/com/example/platform/billing/domain/InjectedMoney.java",
            "record InjectedMoney(double priceAmount) {}",
            "CANONICAL_MONEY_FLOATING_POINT_AUTHORITY_COUNT",
        )

    def test_render_commercial_shadow_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/billing/decision/BillingDecisionEngine.java",
            "class BillingDecisionEngine {}",
            "RENDER_COMMERCIAL_SHADOW_COUNT",
        )

    def test_plan_specific_capability_fork_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "modules/access/entitlement-module/src/main/java/com/example/platform/entitlement/app/InjectedCapabilityPolicy.java",
            'class InjectedCapabilityPolicy { boolean capability(String tier) { return "PRO".equals(tier); } }',
            "PLAN_SPECIFIC_CAPABILITY_BRANCH_COUNT",
        )

    def test_effective_capability_persistence_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "applications/platform-app/src/main/java/com/example/platform/capability/effective/InjectedStore.java",
            "class InjectedStore { JdbcTemplate jdbcTemplate; void save() {} }",
            "EFFECTIVE_CAPABILITY_PERSISTENCE_HITS",
        )

    def test_raw_webhook_payload_persistence_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "payment-module/src/main/java/com/example/platform/payment/infrastructure/InjectedWebhookWriter.java",
            'class InjectedWebhookWriter { String rawPayload; String sql = "INSERT INTO provider_webhook_receipt(raw_payload)"; }',
            "RAW_PAYMENT_WEBHOOK_PAYLOAD_PERSISTENCE_HITS",
        )

    def test_observation_owner_can_only_append(self) -> None:
        table = "observed_runtime_usage"
        owner = guard.TABLE_WRITERS[table]
        for statement in (
            'UPDATE "billing"."observed_runtime_usage" SET quantity_base_units=0',
            r'DELETE FROM \"billing\".\"observed_runtime_usage\"',
            'DELETE FROM ONLY billing.observed_runtime_usage',
            'TRUNCATE TABLE billing.observed_runtime_usage',
            'MERGE INTO billing.observed_runtime_usage',
            'dsl.update(Tables.OBSERVED_RUNTIME_USAGE)',
            'dsl.deleteFrom(schema.Tables.OBSERVED_RUNTIME_USAGE)',
            'INSERT INTO billing.observed_runtime_usage VALUES (?) ON CONFLICT (id) DO UPDATE SET id=?',
            'dsl.insertInto(Tables.OBSERVED_RUNTIME_USAGE).onConflict().doUpdate()',
        ):
            with self.subTest(statement=statement):
                writers, mutations = guard._writers({owner: self.files[owner] + '\n' + statement})
                self.assertEqual({owner}, writers[table])
                self.assertEqual(1, mutations)
        allowed = self.files[owner] + """
            dsl.insertInto(Tables.OBSERVED_RUNTIME_USAGE).onConflict().doNothing();
            INSERT INTO billing.observed_runtime_usage VALUES (?) ON CONFLICT DO NOTHING;
            UPDATE billing.observed_runtime_usage_archive SET value=1;
        """
        writers, mutations = guard._writers({owner: allowed})
        self.assertEqual({owner}, writers[table])
        self.assertEqual(0, mutations)

    def test_observed_runtime_usage_mutation_is_rejected(self) -> None:
        self.assert_mutation_rejected(
            "modules/operations/billing-module/src/main/java/com/example/platform/usage/infrastructure/InjectedObservationMutation.java",
            'class InjectedObservationMutation { String sql = "UPDATE observed_runtime_usage SET quantity = 0"; }',
            "OBSERVED_RUNTIME_USAGE_MUTATION_WRITER_COUNT",
        )

    def test_missing_or_stale_accepted_ancestor_is_rejected(self) -> None:
        self.assertTrue(any("ACCEPTED_ANCESTOR_MISSING" in error
                            for error in guard.validate_accepted_ancestor(False, False)))
        self.assertTrue(any("ACCEPTED_ANCESTOR_NOT_IN_HISTORY" in error
                            for error in guard.validate_accepted_ancestor(True, False)))


class GeneratedSchemaResidueGuardTest(unittest.TestCase):
    def load_fixture(
        self, filename: str = "CleanGenerated.java", source: str = "class CleanGenerated {}"
    ) -> dict[str, str]:
        with tempfile.TemporaryDirectory() as temporary_directory:
            repo = Path(temporary_directory)
            generated_root = repo / guard.GENERATED_SCHEMA_ROOT
            generated_root.mkdir(parents=True)
            (generated_root / filename).write_text(source, encoding="utf-8")
            return guard.load_production_sources(repo)

    def assert_generated_residue_rejected(
        self, filename: str, source: str, metric: str
    ) -> None:
        files = self.load_fixture(filename, source)
        errors, metrics = guard.validate_generated_schema_residue(files)
        self.assertGreater(metrics[metric], 0, metrics)
        self.assertTrue(any(metric in error for error in errors), errors)

    def test_clean_generated_fixture_has_machine_readable_zero_counts(self) -> None:
        files = self.load_fixture()
        errors, metrics = guard.validate_generated_schema_residue(files)
        self.assertEqual([], errors)
        self.assertEqual(0, metrics["H5_STALE_GENERATED_SCHEMA_FILE_COUNT"])
        self.assertEqual(0, metrics["H5_STALE_GENERATED_SCHEMA_REFERENCE_COUNT"])
        self.assertEqual(0, metrics["H5_STALE_GENERATED_SCHEMA_DEFINITION_COUNT"])

    def test_each_exact_generated_definition_form_is_rejected(self) -> None:
        fixtures = {
            "render_usage_record": 'class Injected { Object name = DSL.name("render_usage_record"); }',
            "render_billing_record": 'class Injected { Object name = DSL.name("render_billing_record"); }',
            "RenderUsageRecord": "class RenderUsageRecord {}",
            "RenderBillingRecord": "class RenderBillingRecord {}",
        }
        for form, source in fixtures.items():
            with self.subTest(form=form):
                self.assert_generated_residue_rejected(
                    "InjectedDefinition.java",
                    source,
                    "H5_STALE_GENERATED_SCHEMA_DEFINITION_COUNT",
                )

    def test_each_exact_generated_reference_form_is_rejected(self) -> None:
        fixtures = {
            "render_usage_record": 'class Injected { String name = "render_usage_record"; }',
            "render_billing_record": 'class Injected { String name = "render_billing_record"; }',
            "RenderUsageRecord": "class Injected { RenderUsageRecord reference; }",
            "RenderBillingRecord": "class Injected { RenderBillingRecord reference; }",
        }
        for form, source in fixtures.items():
            with self.subTest(form=form):
                self.assert_generated_residue_rejected(
                    "InjectedReference.java",
                    source,
                    "H5_STALE_GENERATED_SCHEMA_REFERENCE_COUNT",
                )

    def test_stale_generated_definition_filename_is_rejected(self) -> None:
        self.assert_generated_residue_rejected(
            "RenderUsageRecord.java",
            "class InjectedWithoutLegacySymbol {}",
            "H5_STALE_GENERATED_SCHEMA_DEFINITION_COUNT",
        )

    def test_generated_production_root_missing_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            with self.assertRaisesRegex(
                guard.ProductionSourceDiscoveryError,
                "GENERATED_PRODUCTION_ROOT_MISSING",
            ):
                guard.load_production_sources(Path(temporary_directory))

    def test_generated_schema_corpus_empty_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            repo = Path(temporary_directory)
            (repo / guard.GENERATED_SCHEMA_ROOT).mkdir(parents=True)
            with self.assertRaisesRegex(
                guard.ProductionSourceDiscoveryError,
                "GENERATED_SCHEMA_CORPUS_EMPTY",
            ):
                guard.load_production_sources(repo)

    def test_repository_anchored_discovery_includes_future_modules(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            repo = Path(temporary_directory)
            generated_root = repo / guard.GENERATED_SCHEMA_ROOT
            generated_root.mkdir(parents=True)
            (generated_root / "CleanGenerated.java").write_text(
                "class CleanGenerated {}", encoding="utf-8"
            )
            future_source = repo / "future-module/src/main/java/example/FutureSource.java"
            future_source.parent.mkdir(parents=True)
            future_source.write_text("class FutureSource {}", encoding="utf-8")
            files = guard.load_production_sources(repo)
        self.assertIn(
            "future-module/src/main/java/example/FutureSource.java",
            files,
        )


if __name__ == "__main__":
    unittest.main()
