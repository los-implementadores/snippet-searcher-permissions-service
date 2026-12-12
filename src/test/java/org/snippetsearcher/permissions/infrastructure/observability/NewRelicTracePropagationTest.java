package org.snippetsearcher.permissions.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * Tests and local runs have no New Relic agent: the API must then be a no-op that never gets in the
 * way of publishing or handling a message (issue #29).
 */
class NewRelicTracePropagationTest {

  private final NewRelicTracePropagation tracing = new NewRelicTracePropagation();

  @Test
  void hasNoHeadersWithoutTheAgent() {
    assertThat(tracing.currentHeaders()).isEmpty();
  }

  @Test
  void runsTheWorkWithoutTheAgentWhateverTheHeaders() {
    AtomicBoolean ran = new AtomicBoolean();

    tracing.continueTrace(
        "snippet-saved",
        Map.of("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"),
        () -> ran.set(true));

    assertThat(ran).isTrue();
  }

  @Test
  void runsTheWorkWithoutHeaders() {
    AtomicBoolean ran = new AtomicBoolean();

    tracing.continueTrace("snippet-saved", Map.of(), () -> ran.set(true));

    assertThat(ran).isTrue();
  }

  @Test
  void keepsTheFirstValueOfEachHeaderAndDropsHeadersWithoutValues() {
    Map<String, List<String>> headers = new HashMap<>();
    headers.put("traceparent", List.of("00-first-01", "00-second-01"));
    headers.put("tracestate", new ArrayList<>());
    headers.put("newrelic", null);

    assertThat(NewRelicTracePropagation.flatten(headers))
        .containsExactlyEntriesOf(Map.of("traceparent", "00-first-01"));
  }
}
