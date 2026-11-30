package com.arcadiaeditions.fulfillment.shipping.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Source of "now" for timestamps the service sets. Tests on the test profile supply a fixed clock. */
@Configuration
public class ClockConfiguration {

    @Bean
    @Profile("!test")
    public Clock clock() {
        return Clock.systemUTC();
    }
}
