package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.snippetsearcher.permissions.Containers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The inbound consumer and the outbox relay against a real Redis, end to end: a message is written
 * to the inbound stream as the service that owns it would, and the test handlers below play the
 * real ones. Skipped without Docker.
 */
@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:redis-streams;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
          + "DB_CLOSE_DELAY=-1",
      "events.enabled=true",
      "events.poll-interval-ms=100",
      "events.retry-after=300ms",
      "events.max-deliveries=2",
      "events.consumer-name=test"
    })
@Import(RedisStreamsTest.TestHandlers.class)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class RedisStreamsTest {

  private static final String IN = "snippets.out";
  private static final String OUT = "permissions.out";
  private static final String DEAD = "permissions.dead";
  private static final String GROUP = "permissions";
  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  @Autowired private StringRedisTemplate redis;
  @Autowired private JdbcTemplate jdbc;

  @DynamicPropertySource
  static void redis(DynamicPropertyRegistry registry) {
    Containers.redis(registry);
  }

  @Test
  void handlesMessagesAndAcknowledgesThem() {
    String snippetId = UUID.randomUUID().toString();

    send(TestHandlers.ECHO, echo(snippetId));

    await()
        .atMost(TIMEOUT)
        .untilAsserted(() -> assertThat(TestHandlers.handledSnippets()).contains(snippetId));
    await().atMost(TIMEOUT).untilAsserted(() -> assertThat(pendingCount()).isZero());
  }

  @Test
  void ignoresTypesWithoutHandler() {
    String messageId = send("snippet-deleted", "{\"snippetId\":\"s1\",\"ownerId\":\"auth0|ana\"}");

    awaitAcknowledgedWithoutDeadLetter(messageId);
  }

  @Test
  void processesADuplicatedMessageOnce() {
    String snippetId = UUID.randomUUID().toString();
    String messageId = UUID.randomUUID().toString();

    send(messageId, TestHandlers.ECHO, echo(snippetId), null);
    send(messageId, TestHandlers.ECHO, echo(snippetId), null);

    awaitAcknowledgedWithoutDeadLetter(messageId);
    assertThat(TestHandlers.handledSnippets()).containsOnlyOnce(snippetId);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM processed_message WHERE message_id = ?",
                Long.class,
                messageId))
        .isOne();
  }

  @Test
  void retriesFailedMessagesUntilMaxDeliveriesThenDeadLettersThem() {
    String messageId = send(TestHandlers.FAILS, "{}");

    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(entries(DEAD))
                    .anySatisfy(
                        entry -> {
                          assertThat(entry.get("id")).isEqualTo(messageId);
                          assertThat(entry.get("error")).contains("Failed 2 times");
                          assertThat(entry.get("sourceStream")).isEqualTo(IN);
                        }));
    assertThat(TestHandlers.FAILURES.get()).isEqualTo(2);
    await().atMost(TIMEOUT).untilAsserted(() -> assertThat(pendingCount()).isZero());
  }

  @Test
  void movesInvalidPayloadsToTheDeadLetterStreamWithoutRetrying() {
    String messageId = send(TestHandlers.ECHO, "{}");

    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(entries(DEAD))
                    .anySatisfy(
                        entry -> {
                          assertThat(entry.get("id")).isEqualTo(messageId);
                          assertThat(entry.get("error")).contains("snippetId");
                        }));
    await().atMost(TIMEOUT).untilAsserted(() -> assertThat(pendingCount()).isZero());
  }

  @Test
  void publishesThroughTheOutboxWithTheCorrelationIdOfTheMessage() {
    String snippetId = UUID.randomUUID().toString();
    String correlationId = "corr-" + UUID.randomUUID();

    send(UUID.randomUUID().toString(), TestHandlers.ECHO, echo(snippetId), correlationId);

    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(entries(OUT))
                    .anySatisfy(
                        entry -> {
                          assertThat(entry.get("type")).isEqualTo(TestHandlers.ECHOED);
                          assertThat(entry.get("payload")).contains(snippetId);
                          assertThat(entry.get("id")).isNotBlank();
                          assertThat(entry.get("correlationId")).isEqualTo(correlationId);
                        }));
    // The handler ran with the message's correlation id in the MDC, so its logs carry it too.
    assertThat(TestHandlers.CORRELATION_IDS).contains(correlationId);
    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_message", Long.class))
                    .isZero());
  }

  /**
   * The trace of the producer goes through: the handler runs joined to the headers of the inbound
   * entry, and the event it publishes carries the headers of that same trace (issue #29). The test
   * double below plays the agent.
   */
  @Test
  void carriesTheTraceFromTheInboundEntryToTheEventItCauses() {
    String snippetId = UUID.randomUUID().toString();
    String traceparent =
        "00-" + UUID.randomUUID().toString().replace("-", "") + "-b7ad6b7169203331-01";
    Map<String, String> fields =
        new HashMap<>(
            Map.of(
                "id",
                UUID.randomUUID().toString(),
                "type",
                TestHandlers.ECHO,
                "payload",
                echo(snippetId),
                "traceHeaders",
                "{\"traceparent\":\"" + traceparent + "\"}"));
    redis.opsForStream().add(StreamRecords.newRecord().in(IN).ofMap(fields));

    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(entries(OUT))
                    .anySatisfy(
                        entry -> {
                          assertThat(entry.get("payload")).contains(snippetId);
                          assertThat(entry.get("traceHeaders")).contains(traceparent);
                        }));
  }

  @Test
  void publishesWithoutTraceHeadersWhenTheInboundEntryHasNone() {
    String snippetId = UUID.randomUUID().toString();

    send(TestHandlers.ECHO, echo(snippetId));

    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () ->
                assertThat(entries(OUT))
                    .anySatisfy(
                        entry -> {
                          assertThat(entry.get("payload")).contains(snippetId);
                          assertThat(entry).doesNotContainKey("traceHeaders");
                        }));
  }

  private void awaitAcknowledgedWithoutDeadLetter(String messageId) {
    String entryId = lastEntryId();
    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () -> {
              assertThat(lastDeliveredId()).isEqualTo(entryId);
              assertThat(pendingCount()).isZero();
            });
    assertThat(entries(DEAD))
        .noneSatisfy(entry -> assertThat(entry.get("id")).isEqualTo(messageId));
  }

  private static String echo(String snippetId) {
    return "{\"snippetId\":\"" + snippetId + "\"}";
  }

  private String send(String type, String payload) {
    return send(UUID.randomUUID().toString(), type, payload, null);
  }

  private String send(String id, String type, String payload, String correlationId) {
    Map<String, String> fields = new HashMap<>(Map.of("id", id, "type", type, "payload", payload));
    if (correlationId != null) {
      fields.put("correlationId", correlationId);
    }
    redis.opsForStream().add(StreamRecords.newRecord().in(IN).ofMap(fields));
    return id;
  }

  private List<Map<String, String>> entries(String stream) {
    return redis.opsForStream().range(stream, Range.unbounded()).stream()
        .map(MapRecord::getValue)
        .map(RedisStreamsTest::asText)
        .toList();
  }

  private static Map<String, String> asText(Map<Object, Object> fields) {
    Map<String, String> text = new HashMap<>();
    fields.forEach((name, value) -> text.put(name.toString(), value.toString()));
    return text;
  }

  private String lastEntryId() {
    return redis.opsForStream().reverseRange(IN, Range.unbounded()).get(0).getId().getValue();
  }

  private String lastDeliveredId() {
    return redis.opsForStream().groups(IN).stream()
        .filter(group -> GROUP.equals(group.groupName()))
        .map(group -> group.lastDeliveredId())
        .findFirst()
        .orElse(null);
  }

  private long pendingCount() {
    return redis.opsForStream().pending(IN, GROUP).getTotalPendingMessages();
  }

  /**
   * Stand-ins for the real handlers: one answers each message with an event, the other always
   * fails. Registering a handler is just declaring the bean.
   */
  @TestConfiguration
  static class TestHandlers {

    static final String ECHO = "test-echo";
    static final String ECHOED = "test-echoed";
    static final String FAILS = "test-always-fails";
    static final List<EchoPayload> HANDLED = new CopyOnWriteArrayList<>();
    static final List<String> CORRELATION_IDS = new CopyOnWriteArrayList<>();
    static final AtomicInteger FAILURES = new AtomicInteger();

    static List<String> handledSnippets() {
      return HANDLED.stream().map(EchoPayload::snippetId).toList();
    }

    @Bean
    MessageHandler<EchoPayload> echoHandler(EventPublisher events) {
      return MessageHandler.of(
          ECHO,
          EchoPayload.class,
          payload -> {
            HANDLED.add(payload);
            CORRELATION_IDS.add(MDC.get("correlationId"));
            events.publish(ECHOED, Map.of("snippetId", payload.snippetId()));
          });
    }

    /**
     * Plays the agent: the trace a message is handled in is the one of its headers, and an event
     * published meanwhile goes out with them.
     */
    @Bean
    @Primary
    TracePropagation threadTracePropagation() {
      ThreadLocal<Map<String, String>> current = ThreadLocal.withInitial(Map::of);
      return new TracePropagation() {
        @Override
        public Map<String, String> currentHeaders() {
          return current.get();
        }

        @Override
        public void continueTrace(String name, Map<String, String> headers, Runnable work) {
          current.set(headers);
          try {
            work.run();
          } finally {
            current.remove();
          }
        }
      };
    }

    @Bean
    MessageHandler<Object> alwaysFailingHandler() {
      return MessageHandler.of(
          FAILS,
          Object.class,
          payload -> {
            FAILURES.incrementAndGet();
            throw new IllegalStateException("Simulated failure");
          });
    }
  }

  record EchoPayload(@NotBlank String snippetId) {}
}
