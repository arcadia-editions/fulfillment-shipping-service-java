package com.arcadiaeditions.fulfillment.shipping.core.application;

import com.arcadiaeditions.fulfillment.shipping.asyncapi.provider.*;
import com.arcadiaeditions.fulfillment.shipping.core.application.mappers.*;
import com.arcadiaeditions.fulfillment.shipping.core.domain.*;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.*;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.*;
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

    /**
     * Constructor.
     */
    public FulfillmentShippingServiceImpl(
            FulfillmentRepository fulfillmentRepository,
            FulfillmentShippingEventsProducer eventsProducer,
            Clock clock) {
        this.fulfillmentRepository = fulfillmentRepository;
        this.eventsProducer = eventsProducer;
        this.clock = clock;
    }

    public Fulfillment scheduleFulfillment(ScheduleFulfillmentInput input) {

        log.debug("Request scheduleFulfillment: {}", input);

        // redelivery: a Fulfillment exists for orderId, no change, no event
        var existing = fulfillmentRepository.findByOrderId(input.getOrderId());
        if (existing.isPresent()) {
            return existing.get();
        }
        // seam for T-16 (ADR 0002): a FulfillmentDecision stand-in decides FAILED here; only SCHEDULED for now
        var now = clock.instant();
        var fulfillment = fulfillmentShippingServiceMapper.asFulfillment(input);
        fulfillment.setFulfillmentId(UuidV7.generate(now).toString());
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
                    existingFulfillment.setStatus(FulfillmentStatus.READY_TO_SHIP);
                    return existingFulfillment;
                })
                .map(fulfillmentRepository::save)
                .orElseThrow();
        // emit events
        var fulfillmentReadyToShip = eventsMapper.asFulfillmentReadyToShip(fulfillment);
        eventsProducer.onFulfillmentReadyToShip(fulfillmentReadyToShip);
        return fulfillment;
    }

    public Optional<Fulfillment> cancelFulfillment(CancelFulfillmentInput input) {

        log.debug("Request cancelFulfillment: {}", input);

        // TODO CUSTOM_REQUIRED: load the Fulfillment this transition applies to, e.g. by a correlation key in the input
        Optional<Fulfillment> foundFulfillment = Optional.empty();
        var fulfillment = foundFulfillment
                .map(existingFulfillment -> {
                    FulfillmentTransitions.ensureCanCancelFulfillment(existingFulfillment);
                    fulfillmentShippingServiceMapper.update(existingFulfillment, input);
                    existingFulfillment.setStatus(FulfillmentStatus.CANCELLED);
                    return existingFulfillment;
                })
                .map(fulfillmentRepository::save);
        if (fulfillment.isPresent()) {
            // emit events
            var fulfillmentCancelled = eventsMapper.asFulfillmentCancelled(fulfillment.get());
            eventsProducer.onFulfillmentCancelled(fulfillmentCancelled);
        }
        return fulfillment;
    }
}
