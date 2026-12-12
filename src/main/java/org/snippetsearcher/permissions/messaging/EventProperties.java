package org.snippetsearcher.permissions.messaging;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Redis Streams this service talks through. There is no mediator: this service reads another
 * service's {@code .out} stream with its own consumer group, so other services read the same stream
 * without taking messages away from it, and publishes what it did to its own stream.
 *
 * <p>The defaults carry the service's name, which {@code scripts/init-service.sh} set when the
 * service was created.
 *
 * @param enabled whether the outbox relay and the inbound consumer run (off in most tests)
 * @param inboundStream the other service's stream this one reads, e.g. {@code snippets.out}
 * @param outboundStream where this service publishes what happened to it
 * @param deadLetterStream where inbound messages that could not be processed end up
 * @param consumerGroup consumer group shared by every replica of this service
 * @param consumerName name of this replica inside the group
 * @param language the {@code language} of the events this service handles, for a language service
 *     such as printscript: the inbound stream carries the events of every language. Empty (the
 *     default) handles every message, whatever its {@code language}
 * @param batchSize messages read, retried or relayed per poll
 * @param retryAfter how long a failed message waits before it is retried
 * @param maxDeliveries attempts before a message is moved to the dead letter stream
 */
@ConfigurationProperties("events")
public record EventProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("snippets.out") String inboundStream,
    @DefaultValue("permissions.out") String outboundStream,
    @DefaultValue("permissions.dead") String deadLetterStream,
    @DefaultValue("permissions") String consumerGroup,
    @DefaultValue("permissions") String consumerName,
    @DefaultValue("") String language,
    @DefaultValue("100") int batchSize,
    @DefaultValue("30s") Duration retryAfter,
    @DefaultValue("5") int maxDeliveries) {}
