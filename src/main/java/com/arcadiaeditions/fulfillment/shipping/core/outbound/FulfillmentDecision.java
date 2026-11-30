package com.arcadiaeditions.fulfillment.shipping.core.outbound;

/**
 * Outbound port: whether a confirmed order can be scheduled for fulfillment (warehouse, carrier). ADR 0002.
 */
public interface FulfillmentDecision {

    Decision decide(String postalCode);

    /** {@code failureReason} is null when scheduled. */
    record Decision(boolean scheduled, String failureReason) {

        public static Decision scheduledResult() {
            return new Decision(true, null);
        }

        public static Decision failed(String failureReason) {
            return new Decision(false, failureReason);
        }
    }
}
