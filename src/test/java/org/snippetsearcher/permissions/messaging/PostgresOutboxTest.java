package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.Containers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The messaging tables on a real Postgres: the Flyway migrations run there, and a handled message
 * leaves its event in the outbox and its id in processed_message. Skipped without Docker.
 */
@SpringBootTest
@Import(PostgresOutboxTest.Handlers.class)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PostgresOutboxTest {

  @Autowired private MessageDispatcher dispatcher;
  @Autowired private JdbcTemplate jdbc;

  @DynamicPropertySource
  static void postgres(DynamicPropertyRegistry registry) {
    Containers.postgres(registry);
  }

  @Test
  void aHandledMessageLeavesItsEventAndItsIdOnPostgres() {
    String snippetId = UUID.randomUUID().toString();
    String messageId = UUID.randomUUID().toString();

    dispatcher.dispatch(
        new EventMessage(
            messageId, Handlers.TYPE, "corr-1", "{\"snippetId\":\"" + snippetId + "\"}"));
    dispatcher.dispatch(
        new EventMessage(
            messageId, Handlers.TYPE, "corr-1", "{\"snippetId\":\"" + snippetId + "\"}"));

    assertThat(
            jdbc.queryForList(
                "SELECT payload FROM outbox_message WHERE payload LIKE ?",
                String.class,
                "%" + snippetId + "%"))
        .containsExactly("{\"snippetId\":\"" + snippetId + "\"}");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM processed_message WHERE message_id = ?",
                Long.class,
                messageId))
        .isOne();
  }

  @TestConfiguration
  static class Handlers {

    static final String TYPE = "test-postgres";

    @Bean
    MessageHandler<Payload> postgresHandler(EventPublisher events) {
      return MessageHandler.of(
          TYPE,
          Payload.class,
          payload ->
              events.publish("test-postgres-done", Map.of("snippetId", payload.snippetId())));
    }
  }

  record Payload(@NotBlank String snippetId) {}
}
