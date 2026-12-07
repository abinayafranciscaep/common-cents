package dev.commoncents.ledger;

import dev.commoncents.payment.PaymentStatus;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based tests: instead of a few hand-picked examples, jqwik generates hundreds of random
 * inputs (random amounts, currencies and random sequences of payment operations) and checks that
 * the ledger rules hold for every one of them. When a property fails, jqwik shrinks the input to
 * the smallest failing case.
 */
class LedgerInvariantsTest {

    @Property(tries = 1000)
    void everyMovementIsBalanced(@ForAll Postings.Kind kind,
                                 @ForAll @LongRange(min = 1, max = 99_999_999) long amount,
                                 @ForAll("currencies") String currency) {
        List<Postings.Line> lines = Postings.forMovement(kind, amount, currency);
        assertThat(Postings.isBalanced(lines)).isTrue();
        assertThat(lines.stream().mapToLong(Postings.Line::signedAmount).sum()).isZero();
    }

    @Property(tries = 500)
    void anySequenceOfOperationsKeepsTheBooksBalanced(@ForAll("operations") List<Op> ops) {
        List<Intent> intents = new ArrayList<>();
        List<Postings.Line> ledger = new ArrayList<>();

        for (Op op : ops) {
            if (op instanceof Create c) {
                intents.add(new Intent(c.amount()));
                continue;
            }
            if (intents.isEmpty()) {
                continue;
            }
            Intent target = intents.get(op.index() % intents.size());
            PaymentStatus next = op.targetStatus();
            if (!target.status.canTransitionTo(next)) {
                continue; // the real API answers 409 and changes nothing
            }
            target.status = next;
            if (next == PaymentStatus.CAPTURED) {
                ledger.addAll(Postings.forMovement(Postings.Kind.CAPTURE, target.amount, "usd"));
            } else if (next == PaymentStatus.REFUNDED) {
                ledger.addAll(Postings.forMovement(Postings.Kind.REFUND, target.amount, "usd"));
            }
        }

        // 1. The whole ledger sums to zero.
        assertThat(ledger.stream().mapToLong(Postings.Line::signedAmount).sum()).isZero();

        // 2. What we owe merchants equals exactly the captured-and-not-refunded payments.
        long merchantPayable = -ledger.stream()
                .filter(l -> l.account().equals(Postings.MERCHANT_PAYABLE))
                .mapToLong(Postings.Line::signedAmount).sum();
        long expected = intents.stream()
                .filter(i -> i.status == PaymentStatus.CAPTURED)
                .mapToLong(i -> i.amount).sum();
        assertThat(merchantPayable).isEqualTo(expected);

        // 3. No account ever goes the "wrong way" (we never owe a merchant a negative amount).
        assertThat(merchantPayable).isGreaterThanOrEqualTo(0);
    }

    // ----- generators -----

    @Provide
    Arbitrary<String> currencies() {
        return Arbitraries.of("usd", "eur", "gbp", "inr", "jpy");
    }

    @Provide
    Arbitrary<List<Op>> operations() {
        Arbitrary<Integer> index = Arbitraries.integers().between(0, 50);
        Arbitrary<Op> create = Arbitraries.longs().between(1, 99_999_999).map(Create::new);
        Arbitrary<Op> move = Arbitraries.of(PaymentStatus.CONFIRMED, PaymentStatus.CAPTURED,
                        PaymentStatus.REFUNDED, PaymentStatus.CANCELED, PaymentStatus.BLOCKED)
                .flatMap(status -> index.map(i -> (Op) new Move(i, status)));
        return Arbitraries.oneOf(create, move).list().ofMaxSize(80);
    }

    // ----- a tiny in-memory model of payment intents -----

    sealed interface Op permits Create, Move {
        default int index() {
            return 0;
        }

        default PaymentStatus targetStatus() {
            return null;
        }
    }

    record Create(long amount) implements Op {}

    record Move(int index, PaymentStatus targetStatus) implements Op {}

    static final class Intent {
        final long amount;
        PaymentStatus status = PaymentStatus.CREATED;

        Intent(long amount) {
            this.amount = amount;
        }
    }
}
