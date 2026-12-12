package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Several handlers for one type (in printscript, lint and format both react to {@code
 * snippet-saved}): they all run in the dispatcher's transaction, and the message is recorded as
 * processed once. The relay is off in tests, so what they publish is read from the outbox.
 */
@SpringBootTest
@ActiveProfiles("test")
class MessageDispatcherTest {

  @Autowired private MessageDispatcher dispatcher;
  @Autowired private JdbcTemplate jdbc;

  private final String snippetId = UUID.randomUUID().toString();
  private final String messageId = UUID.randomUUID().toString();

  @BeforeEach
  void reset() {
    TwoHandlers.HANDLED.clear();
    TwoHandlers.SECOND_FAILS.set(false);
  }

  @Test
  void everyHandlerOfTheTypeRuns() {
    dispatch(TwoHandlers.TYPE, Map.of("snippetId", snippetId));

    assertThat(published()).containsExactlyInAnyOrder("test-first-done", "test-second-done");
    assertThat(processedCount()).isEqualTo(1);
  }

  @Test
  void ifOneHandlerFailsNothingIsKeptAndTheMessageIsRetried() {
    TwoHandlers.SECOND_FAILS.set(true);
    Map<String, Object> payload = Map.of("snippetId", snippetId);

    assertThatThrownBy(() -> dispatch(TwoHandlers.TYPE, payload))
        .isInstanceOf(IllegalStateException.class)
        .isNotInstanceOf(UnprocessableMessageException.class);
    assertThat(published()).isEmpty();
    assertThat(processedCount()).isZero();

    // The retry runs both handlers again
    TwoHandlers.SECOND_FAILS.set(false);
    dispatch(TwoHandlers.TYPE, payload);

    assertThat(published()).containsExactlyInAnyOrder("test-first-done", "test-second-done");
    assertThat(processedCount()).isEqualTo(1);
  }

  @Test
  void aRedeliveredMessageRunsNoHandler() {
    Map<String, Object> payload = Map.of("snippetId", snippetId);
    dispatch(TwoHandlers.TYPE, payload);

    dispatch(TwoHandlers.TYPE, payload);

    assertThat(published()).hasSize(2);
  }

  @Test
  void aPayloadInvalidForOneHandlerIsUnprocessableAndNoHandlerRuns() {
    // The second handler needs "extra"; the first one would accept this payload
    Map<String, Object> payload = Map.of("snippetId", snippetId);

    assertThatThrownBy(() -> dispatch(TwoHandlers.STRICT_TYPE, payload))
        .isInstanceOf(UnprocessableMessageException.class)
        .hasMessageContaining("extra");
    assertThat(TwoHandlers.HANDLED).doesNotContain(snippetId);
    assertThat(published()).isEmpty();
    assertThat(processedCount()).isZero();
  }

  private void dispatch(String type, Map<String, Object> payload) {
    String json =
        payload.entrySet().stream()
            .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"")
            .reduce((a, b) -> a + "," + b)
            .map(fields -> "{" + fields + "}")
            .orElse("{}");
    dispatcher.dispatch(new EventMessage(messageId, type, "corr-" + snippetId, json));
  }

  private List<String> published() {
    return jdbc.queryForList(
        "SELECT type FROM outbox_message WHERE payload LIKE ?",
        String.class,
        "%" + snippetId + "%");
  }

  private int processedCount() {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM processed_message WHERE message_id = ?",
            Integer.class,
            messageId);
    return count == null ? 0 : count;
  }

  /** Two handlers of the same type, each publishing its own event; the second can be made fail. */
  @TestConfiguration
  static class TwoHandlers {

    static final String TYPE = "test-two-handlers";
    static final String STRICT_TYPE = "test-two-handlers-strict";
    static final List<String> HANDLED = new CopyOnWriteArrayList<>();
    static final AtomicBoolean SECOND_FAILS = new AtomicBoolean();

    @Bean
    MessageHandler<Basic> firstHandler(EventPublisher events) {
      return MessageHandler.of(
          TYPE,
          Basic.class,
          payload -> events.publish("test-first-done", Map.of("snippetId", payload.snippetId())));
    }

    @Bean
    MessageHandler<Basic> secondHandler(EventPublisher events) {
      return MessageHandler.of(
          TYPE,
          Basic.class,
          payload -> {
            events.publish("test-second-done", Map.of("snippetId", payload.snippetId()));
            if (SECOND_FAILS.get()) {
              throw new IllegalStateException("Simulated failure");
            }
          });
    }

    @Bean
    MessageHandler<Basic> lenientHandler() {
      return MessageHandler.of(
          STRICT_TYPE, Basic.class, payload -> HANDLED.add(payload.snippetId()));
    }

    @Bean
    MessageHandler<Strict> strictHandler() {
      return MessageHandler.of(
          STRICT_TYPE, Strict.class, payload -> HANDLED.add(payload.snippetId()));
    }
  }

  record Basic(@NotBlank String snippetId) {}

  record Strict(@NotBlank String snippetId, @NotBlank String extra) {}
}
