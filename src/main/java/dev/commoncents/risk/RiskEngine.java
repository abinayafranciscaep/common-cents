package dev.commoncents.risk;

import java.util.ArrayList;
import java.util.List;

/**
 * A tiny rules engine. Each rule looks at a payment and may vote REVIEW (allow but flag for a
 * human) or BLOCK. The strongest vote wins. Pure Java so the rules are easy to unit-test.
 *
 * <p>Rules:
 * <ul>
 *   <li><b>velocity</b>: too many confirmations by the same customer in the last minute -> BLOCK
 *       (a classic card-testing pattern: a fraudster trying many stolen cards quickly)</li>
 *   <li><b>large_amount</b>: amount at or above the review threshold -> REVIEW</li>
 *   <li><b>very_large_amount</b>: amount at or above the block threshold -> BLOCK</li>
 * </ul>
 */
public final class RiskEngine {

    public enum Outcome { ALLOW, REVIEW, BLOCK }

    public record Decision(Outcome outcome, List<String> reasons) {
        public boolean blocked() {
            return outcome == Outcome.BLOCK;
        }

        public boolean flagged() {
            return outcome != Outcome.ALLOW;
        }
    }

    /**
     * @param amount                   payment amount in minor units
     * @param confirmationsLastMinute  how many intents this customer confirmed (or tried to) in the last 60s,
     *                                 not counting this one
     */
    public record Input(long amount, int confirmationsLastMinute) {}

    private final int velocityMaxPerMinute;
    private final long reviewAmount;
    private final long blockAmount;

    public RiskEngine(int velocityMaxPerMinute, long reviewAmount, long blockAmount) {
        if (reviewAmount > blockAmount) {
            throw new IllegalArgumentException("reviewAmount must not exceed blockAmount");
        }
        this.velocityMaxPerMinute = velocityMaxPerMinute;
        this.reviewAmount = reviewAmount;
        this.blockAmount = blockAmount;
    }

    public Decision evaluate(Input input) {
        Outcome outcome = Outcome.ALLOW;
        List<String> reasons = new ArrayList<>();

        if (input.confirmationsLastMinute() >= velocityMaxPerMinute) {
            outcome = Outcome.BLOCK;
            reasons.add("velocity: " + input.confirmationsLastMinute()
                    + " confirmations in the last minute (limit " + velocityMaxPerMinute + ")");
        }
        if (input.amount() >= blockAmount) {
            outcome = Outcome.BLOCK;
            reasons.add("very_large_amount: " + input.amount() + " >= " + blockAmount);
        } else if (input.amount() >= reviewAmount) {
            if (outcome == Outcome.ALLOW) {
                outcome = Outcome.REVIEW;
            }
            reasons.add("large_amount: " + input.amount() + " >= " + reviewAmount);
        }
        return new Decision(outcome, List.copyOf(reasons));
    }
}
