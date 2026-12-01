package com.arcadiaeditions.fulfillment.shipping.infrastructure.decision;

import com.arcadiaeditions.fulfillment.shipping.core.outbound.FulfillmentDecision;
import org.springframework.stereotype.Component;

/**
 * Deterministic stand-in (ADR 0002): postalCode 00000 fails with CARRIER_UNAVAILABLE, anything else is scheduled.
 */
@Component
public class StandInFulfillmentDecision implements FulfillmentDecision {

    public static final String POSTAL_CODE_CARRIER_UNAVAILABLE = "00000";
    public static final String CARRIER_UNAVAILABLE = "CARRIER_UNAVAILABLE";

    @Override
    public Decision decide(String postalCode) {
        if (POSTAL_CODE_CARRIER_UNAVAILABLE.equals(postalCode)) {
            return Decision.failed(CARRIER_UNAVAILABLE);
        }
        return Decision.scheduledResult();
    }
}
