package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The trace headers are taken when the event is stored, inside the transaction that caused it, and
 * the relay writes them as the {@code traceHeaders} field of the entry (issue #29). The outbox
 * table comes from the real migrations.
 */
class OutboxTraceHeadersTest {

  private static final Map<String, String> HEADERS =
      Map.of(
          "traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
          "newrelic", "eyJ2IjpbMCwxXX0=");

  private final ObjectMapper json = JsonMapper.builder().build();
  private final EmbeddedDatabase database =
      new EmbeddedDatabaseBuilder()
          .setType(EmbeddedDatabaseType.H2)
          .generateUniqueName(true)
          .addScript("db/migration/V1__create_outbox_message.sql")
          .build();
  private final JdbcTemplate jdbc = new JdbcTemplate(database);

  @AfterEach
  void shutdown() {
    database.shutdown();
  }

  @Test
  void storesTheHeadersOfTheCurrentTransactionWithTheEvent() {
    publisher(new RecordingTracePropagation(HEADERS)).publish("lint-finished", Map.of("a", 1));

    String stored = jdbc.queryForObject("SELECT trace_headers FROM outbox_message", String.class);
    assertThat(TraceHeaders.fromJson(json, stored)).isEqualTo(HEADERS);
  }

  @Test
  void storesNoHeadersWithoutATransaction() {
    publisher(TracePropagation.NONE).publish("lint-finished", Map.of("a", 1));

    assertThat(jdbc.queryForObject("SELECT trace_headers FROM outbox_message", String.class))
        .isNull();
  }

  @Test
  void relaysTheStoredHeadersAsTheTraceHeadersField() {
    publisher(new RecordingTracePropagation(HEADERS)).publish("lint-finished", Map.of("a", 1));

    Map<String, String> fields = relayOne();

    assertThat(fields).containsEntry("type", "lint-finished").containsKey("traceHeaders");
    assertThat(TraceHeaders.fromJson(json, fields.get("traceHeaders"))).isEqualTo(HEADERS);
  }

  @Test
  void relaysWithoutTheFieldWhenThereAreNoHeaders() {
    publisher(TracePropagation.NONE).publish("lint-finished", Map.of("a", 1));

    assertThat(relayOne()).containsKeys("id", "type", "payload").doesNotContainKey("traceHeaders");
  }

  private OutboxEventPublisher publisher(TracePropagation tracing) {
    return new OutboxEventPublisher(jdbc, json, tracing);
  }

  @SuppressWarnings("unchecked")
  private Map<String, String> relayOne() {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    StreamOperations<String, Object, Object> stream = mock(StreamOperations.class);
    when(redis.opsForStream()).thenReturn(stream);

    new OutboxRelay(jdbc, redis, defaultProperties()).relay();

    ArgumentCaptor<MapRecord<String, String, String>> record =
        ArgumentCaptor.forClass(MapRecord.class);
    verify(stream).add(record.capture());
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_message", Long.class)).isZero();
    return record.getValue().getValue();
  }

  static EventProperties defaultProperties() {
    return new Binder(new MapConfigurationPropertySource(Map.of()))
        .bindOrCreate("events", EventProperties.class);
  }
}
