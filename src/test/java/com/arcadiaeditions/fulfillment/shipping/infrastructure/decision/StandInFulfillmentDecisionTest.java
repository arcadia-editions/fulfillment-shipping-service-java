package com.arcadiaeditions.fulfillment.shipping.infrastructure.decision;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class StandInFulfillmentDecisionTest {

    private final StandInFulfillmentDecision decision = new StandInFulfillmentDecision();

    @Test
    void postalCodeZerosFailsWithCarrierUnavailable() {
        var result = decision.decide("00000");
        assertFalse(result.scheduled());
        assertEquals("CARRIER_UNAVAILABLE", result.failureReason());
    }

    @Test
    void otherPostalCodeIsScheduled() {
        var result = decision.decide("28001");
        assertTrue(result.scheduled());
        assertNull(result.failureReason());
    }
}
