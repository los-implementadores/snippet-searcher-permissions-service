package org.snippetsearcher.permissions.messaging;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Consumes another service's stream ({@code events.inbound-stream}) with this service's consumer
 * group, so each message goes to one of its replicas. Other services read the same stream with
 * their own groups and get every message too.
 *
 * <p>Each message is processed with its correlation id in the MDC, so every log line about it
 * (handling, retries, dead letter) can be found from the HTTP request that caused it. It is also a
 * transaction of its own in the APM, joined to the trace of the producer when the entry carries
 * {@code traceHeaders} ({@link TracePropagation}).
 *
 * <p>A message is acknowledged only after it was handled (or ignored). One that fails stays pending
 * and is retried once it has been idle for {@code retryAfter}; after {@code maxDeliveries}
 * attempts, or right away if it can never be processed, it is copied to the dead letter stream and
 * acknowledged, so one bad message never blocks the rest.
 */
@Component
@ConditionalOnProperty(name = "events.enabled", havingValue = "true", matchIfMissing = true)
public class InboundStreamConsumer {

  private static final Logger LOGGER = LoggerFactory.getLogger(InboundStreamConsumer.class);

  /**
   * Fields of the message being processed, in the log context: every line written meanwhile (the
   * handlers' too) carries them, so New Relic can filter by message.
   */
  static final String MESSAGE_ID = "messageId";

  static final String MESSAGE_TYPE = "messageType";
  static final String STREAM = "stream";
  private static final Pattern TYPE_NAME = Pattern.compile("[a-z0-9-]{1,64}");

  private final StringRedisTemplate redis;
  private final MessageDispatcher dispatcher;
  private final EventProperties properties;
  private final TracePropagation tracing;
  private final ObjectMapper json;
  private volatile boolean stopped;
  private boolean groupCreated;

  public InboundStreamConsumer(
      StringRedisTemplate redis,
      MessageDispatcher dispatcher,
      EventProperties properties,
      TracePropagation tracing,
      ObjectMapper json) {
    this.redis = redis;
    this.dispatcher = dispatcher;
    this.properties = properties;
    this.tracing = tracing;
    this.json = json;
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
  public void poll() {
    if (stopped) {
      return;
    }
    String stream = properties.inboundStream();
    try {
      if (!groupCreated) {
        createGroup(stream);
        groupCreated = true;
      }
      retryPending(stream);
      readNew(stream);
    } catch (DataAccessException e) {
      // Redis is down: nothing is lost, the messages wait in the stream until the next poll.
      LOGGER.warn("Could not consume {}: {}", stream, e.getMessage());
    }
  }

  private void readNew(String stream) {
    List<MapRecord<String, Object, Object>> records =
        redis
            .opsForStream()
            .read(
                Consumer.from(properties.consumerGroup(), properties.consumerName()),
                StreamReadOptions.empty().count(properties.batchSize()),
                StreamOffset.create(stream, ReadOffset.lastConsumed()));
    if (records != null) {
      records.forEach(this::process);
    }
  }

  /** Retries messages that failed (here or in a replica that died) once they have been idle. */
  private void retryPending(String stream) {
    for (PendingMessage pending :
        redis
            .opsForStream()
            .pending(
                stream, properties.consumerGroup(), Range.unbounded(), properties.batchSize())) {
      if (pending.getElapsedTimeSinceLastDelivery().compareTo(properties.retryAfter()) < 0) {
        continue;
      }
      if (pending.getTotalDeliveryCount() >= properties.maxDeliveries()) {
        deadLetter(stream, pending.getId(), "Failed " + pending.getTotalDeliveryCount() + " times");
        continue;
      }
      // XCLAIM with the same min idle time: if another replica claimed it first, this gets nothing.
      redis
          .opsForStream()
          .claim(
              stream,
              properties.consumerGroup(),
              properties.consumerName(),
              properties.retryAfter(),
              pending.getId())
          .forEach(this::process);
    }
  }

  private void process(MapRecord<String, Object, Object> record) {
    EventMessage message = EventMessage.fromFields(record.getValue(), record.getId().getValue());
    CorrelationIds.with(
        CorrelationIds.of(message),
        () ->
            tracing.continueTrace(
                transactionName(message),
                TraceHeaders.fromJson(json, message.traceHeaders()),
                () -> process(record, message)));
  }

  /**
   * One transaction name per type, so the APM groups them. The type comes from another service:
   * anything that doesn't look like one is grouped as {@code other}, so arbitrary text never
   * becomes a transaction name.
   */
  private static String transactionName(EventMessage message) {
    String type = message.type();
    return type != null && TYPE_NAME.matcher(type).matches() ? type : "other";
  }

  private void process(MapRecord<String, Object, Object> record, EventMessage message) {
    long start = System.nanoTime();
    MDC.put(MESSAGE_ID, message.id());
    MDC.put(MESSAGE_TYPE, String.valueOf(message.type()));
    MDC.put(STREAM, record.getStream());
    try {
      dispatcher.dispatch(message);
      acknowledge(record);
    } catch (UnprocessableMessageException e) {
      LOGGER
          .atError()
          .addKeyValue("outcome", "dead-letter")
          .addKeyValue("durationMs", millisSince(start))
          .log("{} {} cannot be processed: {}", message.type(), message.id(), e.getMessage());
      deadLetter(record, e.getMessage());
    } catch (RuntimeException e) {
      LOGGER
          .atWarn()
          .addKeyValue("outcome", "retry")
          .addKeyValue("durationMs", millisSince(start))
          .setCause(e)
          .log(
              "{} {} failed and will be retried in {}",
              message.type(),
              message.id(),
              properties.retryAfter());
    } finally {
      MDC.remove(MESSAGE_ID);
      MDC.remove(MESSAGE_TYPE);
      MDC.remove(STREAM);
    }
  }

  private static long millisSince(long start) {
    return (System.nanoTime() - start) / 1_000_000;
  }

  private void deadLetter(String stream, RecordId id, String reason) {
    List<MapRecord<String, Object, Object>> records =
        redis.opsForStream().range(stream, Range.just(id.getValue()));
    if (records == null || records.isEmpty()) {
      // Trimmed from the stream: there is nothing left to copy.
      acknowledge(stream, id);
      return;
    }
    MapRecord<String, Object, Object> record = records.get(0);
    EventMessage message = EventMessage.fromFields(record.getValue(), id.getValue());
    CorrelationIds.with(
        CorrelationIds.of(message),
        () -> {
          LOGGER.error(
              "{} {} moved to {}: {}",
              message.type(),
              message.id(),
              properties.deadLetterStream(),
              reason);
          deadLetter(record, reason);
        });
  }

  private void deadLetter(MapRecord<String, Object, Object> record, String reason) {
    Map<String, String> fields = new HashMap<>();
    record.getValue().forEach((name, value) -> fields.put(name.toString(), value.toString()));
    fields.put("error", reason == null ? "unknown" : reason);
    fields.put("sourceStream", record.getStream());
    fields.put("sourceEntryId", record.getId().getValue());
    redis
        .opsForStream()
        .add(StreamRecords.newRecord().in(properties.deadLetterStream()).ofMap(fields));
    acknowledge(record);
  }

  private void acknowledge(MapRecord<String, Object, Object> record) {
    acknowledge(record.getStream(), record.getId());
  }

  private void acknowledge(String stream, RecordId id) {
    redis.opsForStream().acknowledge(stream, properties.consumerGroup(), id);
  }

  /**
   * Creates the stream and the group if they don't exist. The group starts at the beginning of the
   * stream, so messages written before this service ever ran are not lost.
   */
  private void createGroup(String stream) {
    byte[] key = stream.getBytes(StandardCharsets.UTF_8);
    redis.execute(
        (RedisCallback<Void>)
            connection -> {
              createGroup(connection, key);
              return null;
            });
  }

  private void createGroup(RedisConnection connection, byte[] stream) {
    try {
      connection
          .streamCommands()
          .xGroupCreate(stream, properties.consumerGroup(), ReadOffset.from("0-0"), true);
    } catch (DataAccessException e) {
      if (!isGroupAlreadyCreated(e)) {
        throw e;
      }
    }
  }

  private static boolean isGroupAlreadyCreated(Throwable e) {
    for (Throwable cause = e; cause != null; cause = cause.getCause()) {
      if (cause.getMessage() != null && cause.getMessage().contains("BUSYGROUP")) {
        return true;
      }
    }
    return false;
  }
}
