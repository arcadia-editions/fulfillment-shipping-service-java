package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.RecordPaymentCapturedInput;
import com.arcadiaeditions.payments.processing.events.avro.PaymentCaptured;
import java.time.Instant;
import org.mapstruct.Mapper;
import org.mapstruct.factory.Mappers;

/**
 * PaymentCaptured -> RecordPaymentCapturedInput. customerId, customerEmail, amount, currency and
 * providerReference have no target. capturedAt is an ISO-8601 string. Avro strings are CharSequence.
 */
@Mapper
public interface PaymentCapturedConsumerMapper {

    PaymentCapturedConsumerMapper INSTANCE = Mappers.getMapper(PaymentCapturedConsumerMapper.class);

    RecordPaymentCapturedInput asRecordPaymentCapturedInput(PaymentCaptured event);

    default String map(CharSequence value) {
        return value != null ? value.toString() : null;
    }

    /** Null-safe. PaymentCaptured.capturedAt is an ISO-8601 string. */
    default Instant asInstant(CharSequence value) {
        return value != null ? Instant.parse(value) : null;
    }
}
