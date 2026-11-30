package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.CancelFulfillmentInput;
import com.arcadiaeditions.orders.checkout.events.avro.OrderCancelled;
import org.mapstruct.Mapper;
import org.mapstruct.factory.Mappers;

/**
 * OrderCancelled -> CancelFulfillmentInput. version, customerId, customerEmail and cancelledAt
 * have no target. reason is an Avro string (CharSequence), not an enum. Avro strings are CharSequence.
 */
@Mapper
public interface OrderCancelledConsumerMapper {

    OrderCancelledConsumerMapper INSTANCE = Mappers.getMapper(OrderCancelledConsumerMapper.class);

    CancelFulfillmentInput asCancelFulfillmentInput(OrderCancelled event);

    /** Null-safe. OrderCancelled.reason and orderId are Avro strings. */
    default String map(CharSequence value) {
        return value != null ? value.toString() : null;
    }
}
