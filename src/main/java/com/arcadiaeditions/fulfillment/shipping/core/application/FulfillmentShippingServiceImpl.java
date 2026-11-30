package com.arcadiaeditions.fulfillment.shipping.core.application;

import com.arcadiaeditions.fulfillment.shipping.asyncapi.provider.*;
import com.arcadiaeditions.fulfillment.shipping.core.application.mappers.*;
import com.arcadiaeditions.fulfillment.shipping.core.domain.*;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.*;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.*;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.FulfillmentDecision;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.*;
// import com.arcadiaeditions.fulfillment.shipping.events.avro.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service Implementation for managing [Fulfillment].
 */
@Service
@Transactional
@org.jspecify.annotations.NullMarked
public class FulfillmentShippingServiceImpl implements FulfillmentShippingService {

    private final Logger log = LoggerFactory.getLogger(getClass());

    private final FulfillmentShippingServiceMapper fulfillmentShippingServiceMapper =
            FulfillmentShippingServiceMapper.INSTANCE;

    private final FulfillmentRepository fulfillmentRepository;

    private final EventsMapper eventsMapper = EventsMapper.INSTANCE;
    private final FulfillmentShippingEventsProducer eventsProducer;

    /** scheduledAt, failedAt, readyAt, cancelledAt. */
    private final Clock clock;

    /** SCHEDULED or FAILED (ADR 0002). */
    private final FulfillmentDecision fulfillmentDecision;

    /**
     * Constructor.
     */
    public FulfillmentShippingServiceImpl(
            FulfillmentRepository fulfillmentRepository,
            FulfillmentShippingEventsProducer eventsProducer,
            Clock clock,
            FulfillmentDecision fulfillmentDecision) {
        this.fulfillmentRepository = fulfillmentRepository;
        this.eventsProducer = eventsProducer;
        this.clock = clock;
        this.fulfillmentDecision = fulfillmentDecision;
    }

    public Fulfillment scheduleFulfillment(ScheduleFulfillmentInput input) {

        log.debug("Request scheduleFulfillment: {}", input);

        // redelivery: a Fulfillment exists for orderId, no change, no event
        var existing = fulfillmentRepository.findByOrderId(input.getOrderId());
        if (existing.isPresent()) {
            return existing.get();
        }
        var now = clock.instant();
        var decision = fulfillmentDecision.decide(input.getShippingAddress().getPostalCode());
        var fulfillment = fulfillmentShippingServiceMapper.asFulfillment(input);
        fulfillment.setFulfillmentId(UuidV7.generate(now).toString());
        if (!decision.scheduled()) {
            fulfillment.setStatus(FulfillmentStatus.FAILED);
            fulfillment.setFailedAt(now);
            fulfillment.setFailureReason(decision.failureReason());
            fulfillment = fulfillmentRepository.save(fulfillment);
            // emit events
            var fulfillmentFailed = eventsMapper.asFulfillmentFailed(fulfillment);
            // the generated default producer (outbox, ADR 0003) puts the binding into the headers: not null
            eventsProducer.onFulfillmentFailed(
                    fulfillmentFailed, new FulfillmentShippingEventsProducer.FulfillmentFailedHeaders());
            return fulfillment;
        }
        fulfillment.setStatus(FulfillmentStatus.SCHEDULED);
        fulfillment.setScheduledAt(now);
        fulfillment = fulfillmentRepository.save(fulfillment);
        // emit events
        var fulfillmentScheduled = eventsMapper.asFulfillmentScheduled(fulfillment);
        // the generated default producer (outbox, ADR 0003) puts the binding into the headers: they must not be null
        eventsProducer.onFulfillmentScheduled(
                fulfillmentScheduled, new FulfillmentShippingEventsProducer.FulfillmentScheduledHeaders());
        return fulfillment;
    }

    public Optional<Fulfillment> recordPaymentCaptured(RecordPaymentCapturedInput input) {

        log.debug("Request recordPaymentCaptured: {}", input);

        // no Fulfillment, not SCHEDULED, or already recorded (redelivery): no-op, no event
        return fulfillmentRepository
                .findByOrderId(input.getOrderId())
                .filter(existing ->
                        existing.getStatus() == FulfillmentStatus.SCHEDULED && existing.getPaymentCapturedAt() == null)
                .map(existing -> {
                    existing.setPaymentCapturedAt(input.getCapturedAt());
                    return fulfillmentRepository.save(existing);
                });
    }

    public Fulfillment markReadyToShip(Long id) {

        log.debug("Request markReadyToShip: {}", id);

        var fulfillment = fulfillmentRepository
                .findById(id)
                .map(existingFulfillment -> {
                    FulfillmentTransitions.ensureCanMarkReadyToShip(existingFulfillment);
                    // the warehouse ships only after capture: refused, no transition, no event
                    if (existingFulfillment.getPaymentCapturedAt() == null) {
                        throw new PaymentNotCapturedException(existingFulfillment.getFulfillmentId());
                    }
                    existingFulfillment.setStatus(FulfillmentStatus.READY_TO_SHIP);
                    existingFulfillment.setReadyAt(clock.instant());
                    // stand-in carrier values, no warehouse in the demo (ADR 0002)
                    existingFulfillment.setCarrierCode("STAND-IN");
                    existingFulfillment.setTrackingNumber("TRK-" + existingFulfillment.getFulfillmentId());
                    return existingFulfillment;
                })
                .map(fulfillmentRepository::save)
                .orElseThrow();
        // emit events
        var fulfillmentReadyToShip = eventsMapper.asFulfillmentReadyToShip(fulfillment);
        // the generated default producer (outbox, ADR 0003) puts the binding into the headers: not null
        eventsProducer.onFulfillmentReadyToShip(
                fulfillmentReadyToShip, new FulfillmentShippingEventsProducer.FulfillmentReadyToShipHeaders());
        return fulfillment;
    }

    public Optional<Fulfillment> cancelFulfillment(CancelFulfillmentInput input) {

        log.debug("Request cancelFulfillment: {}", input);

        // no Fulfillment, FAILED or CANCELLED: no-op, no event
        var fulfillment = fulfillmentRepository
                .findByOrderId(input.getOrderId())
                .filter(existing -> existing.getStatus() == FulfillmentStatus.SCHEDULED
                        || existing.getStatus() == FulfillmentStatus.READY_TO_SHIP)
                .map(existing -> {
                    FulfillmentTransitions.ensureCanCancelFulfillment(existing);
                    existing.setStatus(FulfillmentStatus.CANCELLED);
                    existing.setCancelledAt(clock.instant());
                    existing.setCancellationReason(input.getReason());
                    return fulfillmentRepository.save(existing);
                });
        if (fulfillment.isPresent()) {
            // emit events
            var fulfillmentCancelled = eventsMapper.asFulfillmentCancelled(fulfillment.get());
            // the generated default producer (outbox, ADR 0003) puts the binding into the headers: not null
            eventsProducer.onFulfillmentCancelled(
                    fulfillmentCancelled, new FulfillmentShippingEventsProducer.FulfillmentCancelledHeaders());
        }
        return fulfillment;
    }
}
