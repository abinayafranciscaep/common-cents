package dev.commoncents.ledger;

import java.util.List;

/**
 * Decides which ledger entries a money movement produces. Pure Java (no database) so the
 * double-entry rules can be property-tested on their own.
 *
 * <p>Chart of accounts (deliberately tiny):
 * <ul>
 *   <li>{@code processor_receivable} (asset): money the card network owes us for captured payments</li>
 *   <li>{@code merchant_payable} (liability): money we owe the merchant</li>
 * </ul>
 *
 * Capture: DEBIT processor_receivable, CREDIT merchant_payable.<br>
 * Refund:  the exact reverse.<br>
 * Every journal therefore has debits == credits, and the sum over the whole ledger is zero.
 */
public final class Postings {

    public static final String PROCESSOR_RECEIVABLE = "processor_receivable";
    public static final String MERCHANT_PAYABLE = "merchant_payable";

    public enum Direction { DEBIT, CREDIT }

    public enum Kind { CAPTURE, REFUND }

    public record Line(String account, Direction direction, long amount, String currency) {
        public Line {
            if (amount <= 0) {
                throw new IllegalArgumentException("ledger amounts must be positive minor units, got " + amount);
            }
        }

        /** +amount for debits, -amount for credits. */
        public long signedAmount() {
            return direction == Direction.DEBIT ? amount : -amount;
        }
    }

    private Postings() {}

    public static List<Line> forMovement(Kind kind, long amount, String currency) {
        return switch (kind) {
            case CAPTURE -> List.of(
                    new Line(PROCESSOR_RECEIVABLE, Direction.DEBIT, amount, currency),
                    new Line(MERCHANT_PAYABLE, Direction.CREDIT, amount, currency));
            case REFUND -> List.of(
                    new Line(MERCHANT_PAYABLE, Direction.DEBIT, amount, currency),
                    new Line(PROCESSOR_RECEIVABLE, Direction.CREDIT, amount, currency));
        };
    }

    /** True if, for every currency, debits equal credits. */
    public static boolean isBalanced(List<Line> lines) {
        return lines.size() >= 2 && lines.stream()
                .collect(java.util.stream.Collectors.groupingBy(Line::currency,
                        java.util.stream.Collectors.summingLong(Line::signedAmount)))
                .values().stream().allMatch(sum -> sum == 0L);
    }
}
