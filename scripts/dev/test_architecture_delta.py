"""Local controls for the optional report. No runtime or repository mutation."""
import datetime
import unittest

from architecture_delta import compare, debts, signals


class DeltaTest(unittest.TestCase):
    def test_changes_need_review_and_have_positive_controls(self):
        ordinary = {"Service.java": "proposal.prepare(id)"}
        self.assertEqual([], compare(signals(ordinary), signals(ordinary)))
        for rule, line in [
            ("mutation-owner", "writer.saveRevision(context, data)"),
            ("workflow-shape", "if (definition.nodes().size() != 8) reject()"),
            ("capability-claim", "return new StubProvider()"),
            ("build-edge", 'runtimeOnly(project(":example"))'),
            ("activation", '@Profile("extra")'),
            ("transport", '@PostMapping("/edits")'),
            ("authority", "@NamedInterface"),
            ("selection-or-receipt", "if (generation != requested) return"),
            ("public-type", "public record Approval(String role) {}"),
        ]:
            with self.subTest(rule=rule):
                mutation = {"Service.java": line}
                self.assertIn(rule, {r["rule"] for r in compare(signals(ordinary),signals(mutation))})
        self.assertTrue(signals({"META-INF/services/example": "com.example.Extra"}))
        self.assertTrue(signals({"V2.sql": "alter table project add column title text"}))

    def test_equal_counts_cannot_hide_replacement_or_expired_exception(self):
        now = datetime.date(2026, 12, 13)
        record = dict(id="one", fingerprint="symbol", area="workflow", owner="workflow",
                      reason="retained", evidence="proof.json", acceptance="read back", status="OPEN",
                      exit="prove replay", review_by="2026-12-20")
        self.assertEqual([], list(debts([record],[record],now)))
        other = dict(record,id="two",evidence="",review_by=now.isoformat())
        results = {r["id"]:r["events"] for r in debts([record],[other],now)}
        self.assertEqual(["unaccounted-removal"],results["one"])
        self.assertEqual(["new","missing-evidence","expired"],results["two"])
        self.assertEqual(["identity-changed"],next(debts([record],[dict(record,fingerprint="new")],now))["events"])
        with self.assertRaises(ValueError):
            list(debts([], [record, record], now))


if __name__ == "__main__":
    unittest.main()
