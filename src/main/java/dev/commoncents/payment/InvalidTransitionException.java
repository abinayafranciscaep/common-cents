package dev.commoncents.payment;

public class InvalidTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final PaymentStatus from;
    private final PaymentStatus to;

    public InvalidTransitionException(PaymentStatus from, PaymentStatus to) {
        super("Cannot move a payment intent from " + from.apiName() + " to " + to.apiName());
        this.from = from;
        this.to = to;
    }

    public PaymentStatus from() {
        return from;
    }

    public PaymentStatus to() {
        return to;
    }
}
