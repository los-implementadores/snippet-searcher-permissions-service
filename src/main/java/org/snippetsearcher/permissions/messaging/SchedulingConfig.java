package org.snippetsearcher.permissions.messaging;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Runs the outbox relay and the inbound consumer. Off when {@code events.enabled} is false. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "events.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {}
