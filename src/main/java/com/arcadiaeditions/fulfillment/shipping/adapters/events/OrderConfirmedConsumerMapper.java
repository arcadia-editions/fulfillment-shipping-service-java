package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.ScheduleFulfillmentInput;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmed;
import org.mapstruct.Mapper;
import org.mapstruct.factory.Mappers;

/**
 * OrderConfirmed -> ScheduleFulfillmentInput. version and confirmedAt have no target.
 * Avro strings are CharSequence.
 */
@Mapper
public interface OrderConfirmedConsumerMapper {

    OrderConfirmedConsumerMapper INSTANCE = Mappers.getMapper(OrderConfirmedConsumerMapper.class);

    ScheduleFulfillmentInput asScheduleFulfillmentInput(OrderConfirmed event);

    default String map(CharSequence value) {
        return value != null ? value.toString() : null;
    }
}
