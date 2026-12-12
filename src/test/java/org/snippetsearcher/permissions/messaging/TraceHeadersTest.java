package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code traceHeaders} field is optional and comes from another service: no headers is no
 * field, and anything that is not a JSON object of text is ignored instead of failing the message.
 */
class TraceHeadersTest {

  private final ObjectMapper json = JsonMapper.builder().build();

  @Test
  void writesNoFieldWithoutHeaders() {
    assertThat(TraceHeaders.toJson(json, null)).isNull();
    assertThat(TraceHeaders.toJson(json, Map.of())).isNull();
  }

  @Test
  void roundTripsTheHeaders() {
    Map<String, String> headers = Map.of("traceparent", "00-abc-01", "tracestate", "nr=1");

    assertThat(TraceHeaders.fromJson(json, TraceHeaders.toJson(json, headers))).isEqualTo(headers);
  }

  @Test
  void readsAMissingOrBlankFieldAsNoHeaders() {
    assertThat(TraceHeaders.fromJson(json, null)).isEmpty();
    assertThat(TraceHeaders.fromJson(json, "  ")).isEmpty();
  }

  @Test
  void ignoresAFieldThatIsNotAJsonObject() {
    assertThat(TraceHeaders.fromJson(json, "{not json")).isEmpty();
    assertThat(TraceHeaders.fromJson(json, "[\"a\"]")).isEmpty();
    assertThat(TraceHeaders.fromJson(json, "\"text\"")).isEmpty();
  }

  @Test
  void keepsOnlyTextValues() {
    assertThat(TraceHeaders.fromJson(json, "{\"traceparent\":\"00-abc-01\",\"n\":1,\"o\":{}}"))
        .containsExactlyEntriesOf(Map.of("traceparent", "00-abc-01"));
  }

  @Test
  void noneRunsTheWorkAndHasNoHeaders() {
    AtomicBoolean ran = new AtomicBoolean();

    TracePropagation.NONE.continueTrace("snippet-saved", Map.of("a", "b"), () -> ran.set(true));

    assertThat(ran).isTrue();
    assertThat(TracePropagation.NONE.currentHeaders()).isEmpty();
  }
}
