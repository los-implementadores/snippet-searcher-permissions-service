package org.snippetsearcher.permissions.messaging;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Moves stored events from the outbox to the outbound stream, oldest first. An event is deleted
 * from the outbox only after Redis accepted it, so a crash in between publishes it twice, never
 * zero times: consumers deduplicate by message id.
 */
@Component
@ConditionalOnProperty(name = "events.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

  private static final Logger LOGGER = LoggerFactory.getLogger(OutboxRelay.class);

  private final JdbcTemplate jdbc;
  private final StringRedisTemplate redis;
  private final EventProperties properties;
  private volatile boolean stopped;

  public OutboxRelay(JdbcTemplate jdbc, StringRedisTemplate redis, EventProperties properties) {
    this.jdbc = jdbc;
    this.redis = redis;
    this.properties = properties;
  }

  /**
   * The context closes Redis while the scheduler may still fire: stop polling first, so shutting
   * down doesn't log a failure for every stopped connection.
   */
  @EventListener(ContextClosedEvent.class)
  public void stop() {
    stopped = true;
  }

  @Scheduled(fixedDelayString = "${events.poll-interval-ms:500}")
  public void relay() {
    if (stopped) {
      return;
    }
    try {
      for (Pending event : nextBatch()) {
        redis
            .opsForStream()
            .add(
                StreamRecords.newRecord()
                    .in(properties.outboundStream())
                    .ofMap(event.message().toFields()));
        jdbc.update("DELETE FROM outbox_message WHERE position = ?", event.position());
        CorrelationIds.with(
            event.message().correlationId(),
            () ->
                LOGGER.info(
                    "Published {} {} to {}",
                    event.message().type(),
                    event.message().id(),
                    properties.outboundStream()));
      }
    } catch (DataAccessException e) {
      // Redis or the database is down: the events stay in the outbox until the next poll.
      LOGGER.warn("Could not relay events to {}: {}", properties.outboundStream(), e.getMessage());
    }
  }

  private List<Pending> nextBatch() {
    return jdbc.query(
        "SELECT position, message_id, type, correlation_id, payload, trace_headers"
            + " FROM outbox_message"
            + " ORDER BY position LIMIT ?",
        (row, index) ->
            new Pending(
                row.getLong("position"),
                new EventMessage(
                    row.getString("message_id"),
                    row.getString("type"),
                    row.getString("correlation_id"),
                    row.getString("payload"),
                    row.getString("trace_headers"))),
        properties.batchSize());
  }

  private record Pending(long position, EventMessage message) {}
}
