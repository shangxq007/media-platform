package com.example.platform.payment.infrastructure;

import com.example.platform.payment.domain.PaymentSettledEvent;
import com.example.platform.payment.domain.ApplyWebhookCommand;
import com.example.platform.payment.domain.BindProviderResultCommand;
import com.example.platform.payment.domain.PaymentState;
import com.example.platform.payment.domain.PaymentTransaction;
import com.example.platform.payment.domain.RefundPaymentCommand;
import com.example.platform.payment.domain.RefundResult;
import com.example.platform.payment.domain.VerifyPaymentCommand;
import com.example.platform.payment.domain.PaymentVerificationResult;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Sole physical SQL writer for Payment transactions, commands, receipts, refunds and outbox. */
@Repository
public class PaymentTransactionJdbcRepository {

    private final JdbcTemplate jdbc;

    public PaymentTransactionJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void lockIdentity(String scope, String key) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", scope + ":" + key);
    }

    public Optional<StoredCommand> findCommand(PrincipalRef principal, String idempotencyKey) {
        return jdbc.query("""
                SELECT transaction_id, payload_fingerprint, result_fingerprint,
                       result_state, result_version
                FROM payment.payment_command WHERE tenant_id = ? AND idempotency_key = ?
                  AND principal_type = ? AND principal_id = ?
                  AND workspace_id = ? AND organization_id = ?
                """, (rs, row) -> new StoredCommand(rs.getString("transaction_id"),
                rs.getString("payload_fingerprint"), rs.getString("result_fingerprint"),
                PaymentState.valueOf(rs.getString("result_state")), rs.getLong("result_version")),
                principal.tenantId(), idempotencyKey, principal.principalType().name(),
                principal.principalId(), normalize(principal.workspaceId()),
                normalize(principal.organizationId())).stream().findFirst();
    }

    public PaymentTransaction bindProviderResult(BindProviderResultCommand command) {
        PaymentTransaction current = requireForUpdate(command.principal(), command.transactionId());
        if (command.state() != PaymentState.PENDING) {
            throw new IllegalStateException("Binding cannot capture or settle a payment");
        }
        if (!current.providerCode().equals(command.providerCode())) {
            throw new IllegalStateException("Payment provider mismatch");
        }
        if (current.providerReference() != null) {
            if (!current.providerReference().equals(command.providerReference())
                    || !normalize(current.redirectUrl()).equals(normalize(command.redirectUrl()))) {
                throw new IllegalStateException("Provider result differs from durable binding");
            }
            return current;
        }
        if (current.version() != command.expectedVersion() || current.state() != PaymentState.INITIATED) {
            throw new IllegalStateException("Provider result CAS or legal transition rejected");
        }
        int updated = jdbc.update("""
                UPDATE payment.payment_transaction
                SET provider_reference = ?, redirect_url = ?, transaction_state = ?,
                    provider_call_claimed_at = NULL, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ? AND transaction_state = 'INITIATED'
                """, command.providerReference(), command.redirectUrl(), command.state().name(),
                Timestamp.from(command.occurredAt()), command.principal().tenantId(),
                command.transactionId(), command.expectedVersion());
        if (updated != 1) throw new IllegalStateException("Provider result CAS rejected");
        return find(command.principal(), command.transactionId()).orElseThrow();
    }

    public PaymentTransaction requireVerificationTarget(VerifyPaymentCommand command) {
        PaymentTransaction current = requireForUpdate(command.principal(), command.transactionId());
        if (!current.providerCode().equals(command.providerCode())
                || !command.providerReference().equals(current.providerReference())) {
            throw new IllegalStateException("Verification transaction binding mismatch");
        }
        if (current.version() != command.expectedVersion()) {
            throw new IllegalStateException("Verification optimistic CAS rejected");
        }
        return current;
    }

    public PaymentTransaction projectVerification(VerifyPaymentCommand command,
                                                  PaymentVerificationResult verification) {
        PaymentTransaction current = requireVerificationTarget(command);
        if (verification.canonicalState() == PaymentState.SETTLED && !verification.verified()) {
            throw new IllegalStateException("Unverified payment cannot settle");
        }
        if (current.state().terminalForProviderProjection()) {
            if (current.state() == verification.canonicalState()) return current;
            throw new IllegalStateException("Verification cannot regress terminal payment state");
        }
        requireLegalProviderTransition(current.state(), verification.canonicalState());
        long captured = verification.canonicalState() == PaymentState.SETTLED
                ? current.amount().amountMinor() : current.capturedAmount().amountMinor();
        int updated = jdbc.update("""
                UPDATE payment.payment_transaction SET transaction_state = ?, captured_amount_minor = ?,
                    version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ? AND transaction_state = ?
                """, verification.canonicalState().name(), captured,
                Timestamp.from(command.occurredAt()), command.principal().tenantId(),
                command.transactionId(), command.expectedVersion(), current.state().name());
        if (updated != 1) throw new IllegalStateException("Verification CAS rejected");
        return find(command.principal(), command.transactionId()).orElseThrow();
    }

    public WebhookReceipt findWebhookReceipt(String providerCode, String eventId) {
        return jdbc.query("""
                SELECT * FROM payment.provider_webhook_receipt WHERE provider_code = ? AND event_id = ?
                """, (rs, row) -> new WebhookReceipt(rs.getString("provider_code"),
                rs.getString("event_id"), rs.getString("payload_sha256"),
                rs.getString("event_type"), rs.getLong("event_cursor"),
                rs.getString("provider_reference"), PaymentState.valueOf(rs.getString("canonical_state")),
                rs.getString("processing_outcome"), rs.getString("transaction_id")),
                providerCode, eventId).stream().findFirst().orElse(null);
    }

    public PaymentTransaction applyWebhook(ApplyWebhookCommand command) {
        PaymentTransaction current = requireForUpdate(command.principal(), command.transactionId());
        if (!current.providerCode().equals(command.providerCode())
                || !command.providerReference().equals(current.providerReference())) {
            throw new IllegalStateException("Webhook transaction binding mismatch");
        }
        String outcome;
        PaymentTransaction result = current;
        Long cursor = current.providerEventCursor();
        if (cursor != null && command.eventCursor() <= cursor) {
            outcome = "IGNORED_STALE";
        } else if (current.state().terminalForProviderProjection()
                && !confirmsVerifiedPayment(current, command)) {
            outcome = "IGNORED_TERMINAL";
        } else {
            if (current.version() != command.expectedVersion()) {
                throw new IllegalStateException("Webhook optimistic CAS rejected");
            }
            if (current.state() != PaymentState.SETTLED) {
                requireLegalProviderTransition(current.state(), command.state());
            }
            long captured = command.state() == PaymentState.SETTLED
                    ? current.amount().amountMinor() : current.capturedAmount().amountMinor();
            int updated = jdbc.update("""
                    UPDATE payment.payment_transaction
                    SET transaction_state = ?, provider_event_cursor = ?, captured_amount_minor = ?,
                        version = version + 1, updated_at = ?
                    WHERE tenant_id = ? AND id = ? AND version = ? AND transaction_state = ?
                    """, command.state().name(), command.eventCursor(), captured,
                    Timestamp.from(command.receivedAt()), command.principal().tenantId(),
                    command.transactionId(), command.expectedVersion(), current.state().name());
            if (updated != 1) throw new IllegalStateException("Webhook CAS rejected");
            result = find(command.principal(), command.transactionId()).orElseThrow();
            outcome = "PROJECTED";
            if (command.state() == PaymentState.SETTLED) insertSettlementOutbox(result, command);
        }
        insertWebhookReceipt(command, outcome);
        return result;
    }

    // The payment row is locked. A poll can establish capture, but only the first
    // verified settlement callback can enqueue fulfillment. Never backfill from a snapshot.
    private boolean confirmsVerifiedPayment(PaymentTransaction current, ApplyWebhookCommand command) {
        if (current.state() != PaymentState.SETTLED || command.state() != PaymentState.SETTLED
                || !current.amount().equals(current.capturedAmount()) || current.refundedAmount().amountMinor() != 0) {
            return false;
        }
        PrincipalRef owner = current.principal();
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM payment.payment_command c
                    WHERE c.tenant_id = ? AND c.transaction_id = ? AND c.result_version = ?
                      AND c.principal_type = ? AND c.principal_id = ?
                      AND c.workspace_id = ? AND c.organization_id = ?
                      AND c.command_type = 'VERIFY' AND c.result_state = 'SETTLED'
                      AND NOT EXISTS (SELECT 1 FROM payment.payment_outbox o
                          WHERE o.tenant_id = c.tenant_id AND o.aggregate_id = c.transaction_id)
                      AND NOT EXISTS (SELECT 1 FROM payment.provider_webhook_receipt w
                          WHERE w.tenant_id = c.tenant_id AND w.transaction_id = c.transaction_id
                            AND w.canonical_state = 'SETTLED' AND w.processing_outcome <> 'IGNORED_STALE')
                      AND NOT EXISTS (SELECT 1 FROM payment.payment_refund r
                          WHERE r.tenant_id = c.tenant_id AND r.transaction_id = c.transaction_id)
                )
                """, Boolean.class, owner.tenantId(), current.transactionId(), current.version(),
                owner.principalType().name(), owner.principalId(),
                normalize(owner.workspaceId()), normalize(owner.organizationId())));
    }

    private void insertWebhookReceipt(ApplyWebhookCommand command, String outcome) {
        jdbc.update("""
                INSERT INTO payment.provider_webhook_receipt
                (id, tenant_id, provider_code, event_id, payload_sha256, event_type, event_cursor,
                 provider_reference, canonical_state, processing_outcome, transaction_id,
                 occurred_at, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, "pwr_" + shortHash(command.fingerprint()), command.principal().tenantId(),
                command.providerCode(), command.eventId(),
                command.payloadSha256(), command.eventType(), command.eventCursor(),
                command.providerReference(), command.state().name(), outcome, command.transactionId(),
                Timestamp.from(command.occurredAt()), Timestamp.from(command.receivedAt()));
    }

    private void insertSettlementOutbox(PaymentTransaction transaction, ApplyWebhookCommand command) {
        jdbc.update("""
                INSERT INTO payment.payment_outbox
                (id, tenant_id, event_type, aggregate_id, dedupe_key, provider_code,
                 provider_reference, checkout_session_id, trace_id, created_at, dispatched_at)
                VALUES (?, ?, 'PAYMENT_SETTLED', ?, ?, ?, ?, ?, ?, ?, NULL)
                """, "pob_" + shortHash(command.fingerprint()), transaction.principal().tenantId(),
                transaction.transactionId(), command.providerCode() + ":" + command.eventId(),
                command.providerCode(), command.providerReference(), transaction.checkoutSessionId(),
                command.traceId(), Timestamp.from(command.receivedAt()));
    }

    public RefundIntent reserveRefund(RefundPaymentCommand command) {
        PaymentTransaction current = requireForUpdate(command.principal(), command.transactionId());
        if (current.version() != command.expectedVersion()) {
            throw new IllegalStateException("Refund optimistic CAS rejected");
        }
        if (current.state() != PaymentState.SETTLED && current.state() != PaymentState.PARTIALLY_REFUNDED) {
            throw new IllegalStateException("Refund requires a settled transaction");
        }
        if (!current.amount().currency().equals(command.amount().currency())) {
            throw new IllegalArgumentException("Refund currency must match captured currency");
        }
        if (!command.originalCaptureReference().equals(current.providerReference())) {
            throw new IllegalStateException("Original capture reference mismatch");
        }
        // Legacy FAILED rows include lost replies and local projection failures.
        // A different key must not spend the same unconfirmed capture.
        Long accounted = jdbc.queryForObject("""
                SELECT CASE WHEN count(*) FILTER (WHERE refund_state <> 'SUCCEEDED') = 0
                            THEN COALESCE(sum(amount_minor), 0) END
                FROM payment.payment_refund WHERE tenant_id = ? AND transaction_id = ?
                """, Long.class, command.principal().tenantId(), command.transactionId());
        if (accounted == null || accounted != current.refundedAmount().amountMinor()) {
            throw new IllegalStateException("Earlier refund requires reconciliation");
        }
        if (command.amount().amountMinor() > current.capturedAmount().amountMinor() - accounted) {
            throw new IllegalStateException("Cumulative refund exceeds captured amount");
        }
        String refundId = "prf_" + shortHash(
                command.principal().tenantId() + ":" + command.idempotencyKey());
        jdbc.update("""
                INSERT INTO payment.payment_refund
                (id, tenant_id, transaction_id, provider_refund_reference,
                 original_capture_reference, amount_minor, currency_code, refund_state,
                 idempotency_key, payload_fingerprint, source, reason, trace_id, created_at, updated_at,
                 provider_call_claimed_at)
                VALUES (?, ?, ?, NULL, ?, ?, ?, 'PROVIDER_CALLING', ?, ?, ?, ?, ?, ?, ?, now())
                """, refundId, command.principal().tenantId(), command.transactionId(),
                command.originalCaptureReference(), command.amount().amountMinor(), command.amount().currency(),
                command.idempotencyKey(), command.fingerprint(), command.source(), command.reason(),
                command.traceId(), Timestamp.from(command.occurredAt()), Timestamp.from(command.occurredAt()));
        saveCommand(command.principal(), command.idempotencyKey(), "REFUND",
                command.transactionId(), command.fingerprint(), null, current.state(), current.version(),
                command.source(), command.reason(), command.traceId(), command.occurredAt());
        return new RefundIntent(refundId, current);
    }

    public void recordRefundAcknowledgement(RefundPaymentCommand command, RefundIntent intent, String reference) {
        lockIdentity(command.principal().tenantId(), command.idempotencyKey());
        int updated = jdbc.update("""
                UPDATE payment.payment_refund SET provider_refund_reference = ?, updated_at = now()
                WHERE tenant_id = ? AND id = ? AND transaction_id = ? AND idempotency_key = ?
                  AND payload_fingerprint = ? AND refund_state = 'PROVIDER_CALLING'
                  AND provider_refund_reference IS NULL
                """, reference, command.principal().tenantId(), intent.refundId(), command.transactionId(),
                command.idempotencyKey(), command.fingerprint());
        if (updated != 1) throw new IllegalStateException("Refund acknowledgement could not be recorded");
        updateCommandResult(command, reference, intent.transaction().state(), intent.transaction().version());
    }

    /** Called with the original command key locked. Recovery never repeats a provider call. */
    public RefundResult recoverRefund(RefundPaymentCommand command, StoredCommand receipt) {
        if (!command.transactionId().equals(receipt.transactionId()) || !command.fingerprint().equals(receipt.fingerprint())
                || receipt.resultFingerprint() == null || receipt.resultFingerprint().isBlank()) {
            throw new IllegalStateException("Refund outcome requires reconciliation");
        }
        PaymentTransaction current = requireForUpdate(command.principal(), command.transactionId());
        String providerRefundReference = receipt.resultFingerprint();
        String refundId = jdbc.query("""
                UPDATE payment.payment_refund SET refund_state = 'SUCCEEDED', updated_at = now()
                WHERE tenant_id = ? AND transaction_id = ? AND idempotency_key = ? AND payload_fingerprint = ?
                  AND refund_state = 'PROVIDER_CALLING' AND provider_refund_reference = ?
                  AND amount_minor = ? AND currency_code = ? AND original_capture_reference = ?
                RETURNING id
                """, (rs, row) -> rs.getString("id"), command.principal().tenantId(), command.transactionId(),
                command.idempotencyKey(), command.fingerprint(), providerRefundReference, command.amount().amountMinor(),
                command.amount().currency(), command.originalCaptureReference()).stream().findFirst().orElse(null);
        if (refundId == null) return priorRefund(command, receipt, current);
        if (current.version() != command.expectedVersion() || current.version() != receipt.resultVersion()
                || current.state() != receipt.resultState()
                || !command.originalCaptureReference().equals(current.providerReference())
                || !command.amount().currency().equals(current.capturedAmount().currency())) {
            throw new IllegalStateException("Refund binding changed after acknowledgement");
        }
        long refunded = Math.addExact(current.refundedAmount().amountMinor(), command.amount().amountMinor());
        if (refunded > current.capturedAmount().amountMinor()) throw new IllegalStateException("Refund exceeds capture");
        PaymentState target = refunded == current.capturedAmount().amountMinor()
                ? PaymentState.REFUNDED : PaymentState.PARTIALLY_REFUNDED;
        int transactionUpdated = jdbc.update("""
                UPDATE payment.payment_transaction SET refunded_amount_minor = ?, transaction_state = ?,
                    version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, refunded, target.name(), Timestamp.from(command.occurredAt()),
                command.principal().tenantId(), command.transactionId(), current.version());
        if (transactionUpdated != 1) throw new IllegalStateException("Refund projection CAS rejected");
        PaymentTransaction result = find(command.principal(), command.transactionId()).orElseThrow();
        updateCommandResult(command, providerRefundReference, result.state(), result.version());
        return new RefundResult(refundId, result.transactionId(), result.state(),
                result.refundedAmount(), result.version(), providerRefundReference);
    }

    private RefundResult priorRefund(RefundPaymentCommand command, StoredCommand receipt, PaymentTransaction current) {
        if (receipt.resultState() != PaymentState.REFUNDED && receipt.resultState() != PaymentState.PARTIALLY_REFUNDED) {
            throw new IllegalStateException("Refund receipt lacks a confirmed projection");
        }
        // The current transaction may include later refunds. Replay the original version.
        return jdbc.query("""
                SELECT r.id, (
                    SELECT sum(p.amount_minor) FILTER (WHERE c.result_version <= ?)
                    FROM payment.payment_refund p
                    LEFT JOIN payment.payment_command c ON c.tenant_id = p.tenant_id
                        AND c.idempotency_key = p.idempotency_key AND c.transaction_id = p.transaction_id
                        AND c.command_type = 'REFUND' AND c.result_fingerprint = p.provider_refund_reference
                    WHERE p.tenant_id = r.tenant_id AND p.transaction_id = r.transaction_id
                      AND p.refund_state = 'SUCCEEDED'
                    HAVING count(*) = count(c.id) AND sum(p.amount_minor) = ?
                ) AS cumulative
                FROM payment.payment_refund r
                WHERE r.tenant_id = ? AND r.transaction_id = ? AND r.idempotency_key = ?
                  AND r.payload_fingerprint = ? AND r.refund_state = 'SUCCEEDED'
                  AND r.provider_refund_reference = ? AND r.currency_code = ? AND r.amount_minor = ?
                """, (rs, row) -> {
                    var total = rs.getBigDecimal("cumulative");
                    if (total == null) throw new IllegalStateException("Incomplete refund history");
                    return new RefundResult(rs.getString("id"), command.transactionId(), receipt.resultState(),
                            new Money(total.longValueExact(), command.amount().currency()), receipt.resultVersion(),
                            receipt.resultFingerprint());
                }, receipt.resultVersion(), current.refundedAmount().amountMinor(),
                command.principal().tenantId(), command.transactionId(), command.idempotencyKey(),
                command.fingerprint(), receipt.resultFingerprint(), command.amount().currency(), command.amount().amountMinor())
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("Refund replay result unavailable"));
    }

    public void saveCommand(PrincipalRef principal, String idempotencyKey, String type,
                            String transactionId, String fingerprint, String resultFingerprint,
                            PaymentState resultState, long resultVersion, String source,
                            String reason, String traceId, Instant at) {
        jdbc.update("""
                INSERT INTO payment.payment_command
                (id, tenant_id, principal_type, principal_id, workspace_id, organization_id,
                 idempotency_key, command_type, transaction_id,
                 payload_fingerprint, result_fingerprint, result_state, result_version,
                 source, reason, trace_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, "pcm_" + shortHash(principal.tenantId() + ":" + idempotencyKey),
                principal.tenantId(), principal.principalType().name(), principal.principalId(),
                normalize(principal.workspaceId()), normalize(principal.organizationId()),
                idempotencyKey, type, transactionId, fingerprint, resultFingerprint,
                resultState.name(), resultVersion, source, reason, traceId, Timestamp.from(at));
    }

    private void updateCommandResult(RefundPaymentCommand command, String reference, PaymentState state, long version) {
        PrincipalRef principal = command.principal();
        int updated = jdbc.update("""
                UPDATE payment.payment_command SET result_fingerprint = ?, result_state = ?, result_version = ?
                WHERE tenant_id = ? AND idempotency_key = ? AND command_type = 'REFUND'
                  AND principal_type = ? AND principal_id = ? AND workspace_id = ? AND organization_id = ?
                  AND transaction_id = ? AND payload_fingerprint = ?
                """, reference, state.name(), version, principal.tenantId(), command.idempotencyKey(),
                principal.principalType().name(), principal.principalId(), normalize(principal.workspaceId()),
                normalize(principal.organizationId()), command.transactionId(), command.fingerprint());
        if (updated != 1) throw new IllegalStateException("Refund receipt mismatch");
    }

    public Optional<PaymentTransaction> find(PrincipalRef principal, String transactionId) {
        return jdbc.query("""
                SELECT * FROM payment.payment_transaction
                WHERE tenant_id = ? AND id = ? AND principal_type = ? AND principal_id = ?
                  AND workspace_id = ? AND organization_id = ?
                """, this::mapTransaction, principal.tenantId(), transactionId,
                principal.principalType().name(), principal.principalId(),
                normalize(principal.workspaceId()), normalize(principal.organizationId()))
                .stream().findFirst();
    }

    public Optional<PaymentTransaction> findByCheckout(PrincipalRef principal, String checkoutSessionId) {
        return jdbc.query("""
                SELECT * FROM payment.payment_transaction
                WHERE tenant_id = ? AND checkout_session_id = ?
                  AND principal_type = ? AND principal_id = ?
                  AND workspace_id = ? AND organization_id = ?
                """, this::mapTransaction, principal.tenantId(), checkoutSessionId,
                principal.principalType().name(), principal.principalId(),
                normalize(principal.workspaceId()), normalize(principal.organizationId()))
                .stream().findFirst();
    }

    public Optional<PaymentTransaction> findByProviderReference(String providerCode, String providerReference) {
        return jdbc.query("SELECT * FROM payment.payment_transaction WHERE provider_code = ? AND provider_reference = ?",
                this::mapTransaction, providerCode, providerReference).stream().findFirst();
    }

    public Optional<PaymentSettledEvent> claimNextOutbox() {
        // Do not consume unresolved refunds or orphaned references. Lock the payment
        // with the outbox and then recheck refund intent under a fresh statement snapshot.
        var next = jdbc.query("""
                SELECT o.id as event_id, o.trace_id as event_trace, t.*
                FROM payment.payment_outbox o
                JOIN payment.payment_transaction t ON t.tenant_id=o.tenant_id AND t.id=o.aggregate_id
                    AND t.provider_code=o.provider_code AND t.provider_reference=o.provider_reference
                    AND t.checkout_session_id=o.checkout_session_id
                WHERE o.dispatched_at IS NULL AND o.event_type='PAYMENT_SETTLED'
                    AND t.transaction_state='SETTLED' AND t.refunded_amount_minor=0
                    AND t.captured_amount_minor=t.amount_minor AND t.amount_minor>0
                    AND NOT EXISTS (SELECT 1 FROM payment.payment_refund r
                        WHERE r.tenant_id=t.tenant_id AND r.transaction_id=t.id AND r.refund_state<>'FAILED')
                ORDER BY o.created_at, o.id LIMIT 1 FOR UPDATE OF o,t SKIP LOCKED
                """, (rs, row) -> {
            var payment = mapTransaction(rs, row);
            return new PaymentSettledEvent(rs.getString("event_id"), payment.transactionId(),
                    payment.principal(), payment.providerCode(), payment.providerReference(),
                    payment.checkoutSessionId(), rs.getString("event_trace"),
                    payment.orderId(), payment.capturedAmount());
        }).stream().findFirst();
        return next.filter(event -> Boolean.FALSE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM payment.payment_refund
                    WHERE tenant_id=? AND transaction_id=? AND refund_state<>'FAILED')
                """, Boolean.class, event.payer().tenantId(), event.transactionId())));
    }

    public void markOutboxDispatched(String eventId) {
        int updated = jdbc.update("""
                UPDATE payment.payment_outbox SET dispatched_at = now()
                WHERE id = ? AND dispatched_at IS NULL
                """, eventId);
        if (updated != 1) throw new IllegalStateException("Payment outbox event was not pending");
    }

    private PaymentTransaction requireForUpdate(PrincipalRef principal, String transactionId) {
        return jdbc.query("""
                SELECT * FROM payment.payment_transaction
                WHERE tenant_id = ? AND id = ? AND principal_type = ? AND principal_id = ?
                  AND workspace_id = ? AND organization_id = ? FOR UPDATE
                """, this::mapTransaction, principal.tenantId(), transactionId,
                principal.principalType().name(), principal.principalId(),
                normalize(principal.workspaceId()), normalize(principal.organizationId()))
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("Payment transaction not found for principal"));
    }

    private PaymentTransaction mapTransaction(ResultSet rs, int row) throws SQLException {
        String workspace = denormalize(rs.getString("workspace_id"));
        String organization = denormalize(rs.getString("organization_id"));
        PrincipalRef principal = new PrincipalRef(rs.getString("tenant_id"),
                PrincipalType.valueOf(rs.getString("principal_type")), rs.getString("principal_id"),
                workspace, organization);
        String currency = rs.getString("currency_code");
        return new PaymentTransaction(rs.getString("id"), principal, rs.getString("order_id"),
                rs.getString("checkout_session_id"), rs.getString("provider_code"),
                rs.getString("provider_reference"), rs.getString("redirect_url"),
                new Money(rs.getLong("amount_minor"), currency),
                PaymentState.valueOf(rs.getString("transaction_state")),
                (Long) rs.getObject("provider_event_cursor"),
                new Money(rs.getLong("captured_amount_minor"), currency),
                new Money(rs.getLong("refunded_amount_minor"), currency), rs.getLong("version"),
                rs.getString("source"), rs.getString("trace_id"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    private static void requireLegalProviderTransition(PaymentState from, PaymentState to) {
        boolean legal = switch (from) {
            case INITIATED, PENDING -> to == PaymentState.PENDING || to == PaymentState.AUTHORIZED
                    || to == PaymentState.SETTLED || to == PaymentState.FAILED || to == PaymentState.CANCELLED;
            case AUTHORIZED -> to == PaymentState.AUTHORIZED || to == PaymentState.SETTLED
                    || to == PaymentState.FAILED || to == PaymentState.CANCELLED;
            default -> false;
        };
        if (!legal) throw new IllegalStateException("Illegal payment state transition " + from + " -> " + to);
    }

    private static String shortHash(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String normalize(String value) { return value == null ? "" : value; }
    private static String denormalize(String value) { return value == null || value.isEmpty() ? null : value; }

    public record StoredCommand(String transactionId, String fingerprint, String resultFingerprint,
                                PaymentState resultState, long resultVersion) {}
    public record WebhookReceipt(String providerCode, String eventId, String payloadSha256,
                                 String eventType, long eventCursor, String providerReference,
                                 PaymentState state, String outcome, String transactionId) {}
    public record RefundIntent(String refundId, PaymentTransaction transaction) {}
}
