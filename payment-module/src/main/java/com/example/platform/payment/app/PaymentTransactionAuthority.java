package com.example.platform.payment.app;

import com.example.platform.payment.domain.ApplyWebhookCommand;
import com.example.platform.payment.domain.BindProviderResultCommand;
import com.example.platform.payment.domain.InitiateCheckoutCommand;
import com.example.platform.payment.domain.PaymentProvider;
import com.example.platform.payment.domain.PaymentState;
import com.example.platform.payment.domain.PaymentTransaction;
import com.example.platform.payment.domain.PaymentVerificationResult;
import com.example.platform.payment.domain.ProviderRefundRequest;
import com.example.platform.payment.domain.ProviderRefundResult;
import com.example.platform.payment.domain.ProviderVerificationRequest;
import com.example.platform.payment.domain.RefundPaymentCommand;
import com.example.platform.payment.domain.RefundResult;
import com.example.platform.payment.domain.VerifyPaymentCommand;
import com.example.platform.payment.infrastructure.PaymentTransactionJdbcRepository;
import com.example.platform.shared.commercial.PrincipalRef;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Sole Payment-owned command authority. Provider calls are fenced by durable intents. */
@Service
public class PaymentTransactionAuthority {

    private final Map<String, PaymentProvider> providers;
    private final PaymentTransactionJdbcRepository repository;
    private final TransactionTemplate transactions;

    public PaymentTransactionAuthority(List<PaymentProvider> providers,
                                       PaymentTransactionJdbcRepository repository,
                                       PlatformTransactionManager transactionManager) {
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(
                provider -> provider.code().value(), provider -> provider));
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** Reconcile a retained receipt without creating or resubmitting a checkout. */
    public PaymentTransaction readCheckoutReceipt(InitiateCheckoutCommand command) {
        var prior = repository.findCommand(command.principal(), command.idempotencyKey())
                .orElseThrow(() -> new IllegalStateException("No historical checkout receipt"));
        requireFingerprint(prior.fingerprint(), command.fingerprint(), "checkout");
        if (!prior.transactionId().equals(command.transactionId())) {
            throw new IllegalStateException("Checkout receipt transaction mismatch");
        }
        return repository.find(command.principal(), prior.transactionId()).orElseThrow();
    }

    public PaymentTransaction bindProviderResult(BindProviderResultCommand command) {
        return required(transactions.execute(status -> {
            repository.lockIdentity(command.principal().tenantId(), command.idempotencyKey());
            PaymentTransactionJdbcRepository.StoredCommand prior = repository
                    .findCommand(command.principal(), command.idempotencyKey()).orElse(null);
            if (prior != null) {
                requireFingerprint(prior.fingerprint(), command.fingerprint(), "provider result");
                return repository.find(command.principal(), prior.transactionId()).orElseThrow();
            }
            PaymentTransaction result = repository.bindProviderResult(command);
            repository.saveCommand(command.principal(), command.idempotencyKey(), "BIND_PROVIDER",
                    command.transactionId(), command.fingerprint(), command.providerReference(),
                    result.state(), result.version(), command.source(), command.reason(),
                    command.traceId(), command.occurredAt());
            return result;
        }));
    }

    public PaymentTransaction verifyPayment(VerifyPaymentCommand command) {
        Optional<PaymentTransaction> replay = required(transactions.execute(status -> {
            Optional<PaymentTransaction> previous = verificationReplay(command);
            if (previous.isEmpty()) repository.requireVerificationTarget(command);
            return previous;
        }));
        if (replay.isPresent()) return replay.get();
        PaymentProvider provider = requireProvider(command.providerCode());
        PaymentVerificationResult verification = provider.verifyPayment(new ProviderVerificationRequest(
                command.providerReference(), command.idempotencyKey(), command.traceId()));
        return required(transactions.execute(status -> {
            Optional<PaymentTransaction> concurrent = verificationReplay(command);
            if (concurrent.isPresent()) return concurrent.get();
            PaymentTransaction result = repository.projectVerification(command, verification);
            repository.saveCommand(command.principal(), command.idempotencyKey(), "VERIFY",
                    command.transactionId(), command.fingerprint(), verification.externalState(),
                    result.state(), result.version(), command.source(), command.reason(),
                    command.traceId(), command.occurredAt());
            return result;
        }));
    }

    private Optional<PaymentTransaction> verificationReplay(VerifyPaymentCommand command) {
        repository.lockIdentity(command.principal().tenantId(), command.idempotencyKey());
        return repository.findCommand(command.principal(), command.idempotencyKey()).map(prior -> {
            requireFingerprint(prior.fingerprint(), command.fingerprint(), "verification");
            return repository.find(command.principal(), prior.transactionId()).orElseThrow();
        });
    }

    public PaymentTransaction applyWebhook(ApplyWebhookCommand command) {
        return required(transactions.execute(status -> {
            repository.lockIdentity(command.providerCode(), command.eventId());
            PaymentTransactionJdbcRepository.WebhookReceipt prior =
                    repository.findWebhookReceipt(command.providerCode(), command.eventId());
            if (prior != null) {
                boolean exact = prior.payloadSha256().equals(command.payloadSha256())
                        && prior.eventType().equals(command.eventType())
                        && prior.eventCursor() == command.eventCursor()
                        && prior.providerReference().equals(command.providerReference())
                        && prior.state() == command.state()
                        && prior.transactionId().equals(command.transactionId());
                if (!exact) throw new IllegalStateException("Provider event ID reused with different payload or state");
                return repository.find(command.principal(), prior.transactionId()).orElseThrow();
            }
            return repository.applyWebhook(command);
        }));
    }

    public RefundResult refund(RefundPaymentCommand command) {
        // The claim and the provider acknowledgement must each commit before the next step.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Refund requires its own transaction boundaries");
        }
        RefundReservation reservation = required(transactions.execute(status -> {
            repository.lockIdentity(command.principal().tenantId(), command.idempotencyKey());
            var prior = repository.findCommand(command.principal(), command.idempotencyKey());
            if (prior.isPresent()) {
                requireFingerprint(prior.get().fingerprint(), command.fingerprint(), "refund");
                return new RefundReservation(null, repository.recoverRefund(command, prior.get()), null);
            }
            var intent = repository.reserveRefund(command);
            return new RefundReservation(intent, null, requireProvider(intent.transaction().providerCode()));
        }));
        if (reservation.replay() != null) return reservation.replay();

        var intent = reservation.intent();
        ProviderRefundResult result = reservation.provider().refund(new ProviderRefundRequest(
                intent.transaction().providerReference(), command.originalCaptureReference(),
                command.amount(), command.idempotencyKey(), command.traceId()));
        if (!result.succeeded()) {
            throw new IllegalStateException("Refund outcome requires reconciliation");
        }
        transactions.executeWithoutResult(status -> repository.recordRefundAcknowledgement(
                command, intent, result.providerRefundReference()));
        return required(transactions.execute(status -> {
            repository.lockIdentity(command.principal().tenantId(), command.idempotencyKey());
            var receipt = repository.findCommand(command.principal(), command.idempotencyKey()).orElseThrow();
            return repository.recoverRefund(command, receipt);
        }));
    }

    public Optional<PaymentTransaction> find(PrincipalRef principal, String transactionId) {
        return repository.find(principal, transactionId);
    }

    public Optional<PaymentTransaction> findByCheckout(PrincipalRef principal, String checkoutSessionId) {
        return repository.findByCheckout(principal, checkoutSessionId);
    }

    public Optional<PaymentTransaction> findByProviderReference(String providerCode, String providerReference) {
        return repository.findByProviderReference(providerCode, providerReference);
    }

    private PaymentProvider requireProvider(String providerCode) {
        PaymentProvider provider = providers.get(providerCode);
        if (provider == null) throw new IllegalArgumentException("Unknown payment provider: " + providerCode);
        return provider;
    }

    private static void requireFingerprint(String stored, String actual, String commandName) {
        if (!stored.equals(actual)) {
            throw new IllegalStateException("Idempotency key reused with different " + commandName + " payload");
        }
    }

    private static <T> T required(T value) {
        if (value == null) throw new IllegalStateException("Payment transaction unexpectedly returned no result");
        return value;
    }

    private record RefundReservation(PaymentTransactionJdbcRepository.RefundIntent intent,
                                     RefundResult replay, PaymentProvider provider) {}
}
