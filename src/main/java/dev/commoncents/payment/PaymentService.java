package dev.commoncents.payment;

import dev.commoncents.CommonCentsProperties;
import dev.commoncents.common.ApiException;
import dev.commoncents.common.Ids;
import dev.commoncents.ledger.LedgerService;
import dev.commoncents.ledger.Postings;
import dev.commoncents.risk.RiskEngine;
import dev.commoncents.webhook.OutboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Payment intent lifecycle. Every state-changing method:
 * <ol>
 *   <li>locks the intent row (SELECT ... FOR UPDATE),</li>
 *   <li>asks the state machine whether the move is legal (409 if not),</li>
 *   <li>updates the row, writes ledger entries if money moves, and queues a webhook event,</li>
 * </ol>
 * all in one transaction, so they all happen or none do.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final Pattern CURRENCY = Pattern.compile("[a-z]{3}");
    private static final long MAX_AMOUNT = 99_999_999L;
    private static final int VELOCITY_WINDOW_SECONDS = 60;

    public record CreatePaymentIntentRequest(String customerId, Long amount, String currency, String description) {}

    private final PaymentIntentRepository repo;
    private final LedgerService ledger;
    private final OutboxService outbox;
    private final RiskEngine risk;

    public PaymentService(PaymentIntentRepository repo, LedgerService ledger, OutboxService outbox,
                          CommonCentsProperties props) {
        this.repo = repo;
        this.ledger = ledger;
        this.outbox = outbox;
        CommonCentsProperties.Risk r = props.risk();
        this.risk = new RiskEngine(r.velocityMaxPerMinute(), r.reviewAmount(), r.blockAmount());
    }

    @Transactional
    public PaymentIntent create(CreatePaymentIntentRequest req) {
        if (req == null || req.customerId() == null || req.customerId().isBlank()) {
            throw ApiException.badRequest("parameter_missing", "customer_id is required");
        }
        if (req.amount() == null || req.amount() <= 0 || req.amount() > MAX_AMOUNT) {
            throw ApiException.badRequest("amount_invalid",
                    "amount must be a whole number of minor units between 1 and " + MAX_AMOUNT);
        }
        String currency = req.currency() == null ? "" : req.currency().toLowerCase();
        if (!CURRENCY.matcher(currency).matches()) {
            throw ApiException.badRequest("currency_invalid", "currency must be a 3-letter ISO code such as usd");
        }
        if (req.description() != null && req.description().length() > 500) {
            throw ApiException.badRequest("parameter_invalid", "description must be at most 500 characters");
        }
        if (!repo.customerExists(req.customerId())) {
            throw ApiException.notFound("customer", req.customerId());
        }
        PaymentIntent created = repo.insert(Ids.newId("pi"), req.customerId(), req.amount(), currency, req.description());
        outbox.publish("payment_intent.created", created);
        return created;
    }

    /** CREATED -> CONFIRMED (or BLOCKED if the risk rules say so). */
    @Transactional
    public PaymentIntent confirm(String id) {
        PaymentIntent pi = lockOrThrow(id);
        pi.state().requireTransitionTo(PaymentStatus.CONFIRMED);

        // Serialise confirmations per customer so the velocity count cannot be raced.
        repo.lockCustomer(pi.customerId());
        int recent = repo.countConfirmationAttemptsSince(pi.customerId(), VELOCITY_WINDOW_SECONDS);
        RiskEngine.Decision decision = risk.evaluate(new RiskEngine.Input(pi.amount(), recent));

        PaymentStatus next = decision.blocked() ? PaymentStatus.BLOCKED : PaymentStatus.CONFIRMED;
        PaymentIntent updated = repo.markConfirmationAttempt(id, next, decision.flagged(), decision.reasons());
        if (decision.blocked()) {
            log.warn("Blocked payment intent {}: {}", id, decision.reasons());
            outbox.publish("payment_intent.blocked", updated);
        } else {
            outbox.publish("payment_intent.confirmed", updated);
        }
        return updated;
    }

    /** CONFIRMED -> CAPTURED. This is where money moves, so the ledger is written here. */
    @Transactional
    public PaymentIntent capture(String id) {
        PaymentIntent pi = lockOrThrow(id);
        pi.state().requireTransitionTo(PaymentStatus.CAPTURED);
        PaymentIntent updated = repo.updateStatus(id, PaymentStatus.CAPTURED);
        ledger.post(Postings.Kind.CAPTURE, id, pi.amount(), pi.currency());
        outbox.publish("payment_intent.captured", updated);
        return updated;
    }

    /** CAPTURED -> REFUNDED (full refund). Posts the reversing ledger journal. */
    @Transactional
    public PaymentIntent refund(String id) {
        PaymentIntent pi = lockOrThrow(id);
        pi.state().requireTransitionTo(PaymentStatus.REFUNDED);
        PaymentIntent updated = repo.updateStatus(id, PaymentStatus.REFUNDED);
        ledger.post(Postings.Kind.REFUND, id, pi.amount(), pi.currency());
        outbox.publish("payment_intent.refunded", updated);
        return updated;
    }

    /** CREATED or CONFIRMED -> CANCELED. No money has moved yet, so no ledger entries. */
    @Transactional
    public PaymentIntent cancel(String id) {
        PaymentIntent pi = lockOrThrow(id);
        pi.state().requireTransitionTo(PaymentStatus.CANCELED);
        PaymentIntent updated = repo.updateStatus(id, PaymentStatus.CANCELED);
        outbox.publish("payment_intent.canceled", updated);
        return updated;
    }

    public PaymentIntent get(String id) {
        return repo.findById(id).orElseThrow(() -> ApiException.notFound("payment_intent", id));
    }

    public List<PaymentIntent> listForCustomer(String customerId, int limit) {
        return repo.listByCustomer(customerId, Math.max(1, Math.min(limit, 100)));
    }

    private PaymentIntent lockOrThrow(String id) {
        return repo.findByIdForUpdate(id).orElseThrow(() -> ApiException.notFound("payment_intent", id));
    }
}
