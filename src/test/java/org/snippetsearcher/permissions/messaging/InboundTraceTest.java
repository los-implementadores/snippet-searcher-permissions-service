package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each inbound message is processed as a transaction of its own, joined to the trace of the
 * producer when the entry brings {@code traceHeaders}, and processed the same as before when it
 * doesn't (issue #29). Redis and the dispatcher are doubles: this is only about the trace.
 */
class InboundTraceTest {

  private static final String STREAM = "snippets.out";

  private final RecordingTracePropagation tracing = new RecordingTracePropagation(Map.of());
  private final MessageDispatcher dispatcher = mock(MessageDispatcher.class);
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final StreamOperations<String, Object, Object> stream = mock(StreamOperations.class);

  /** Whether each dispatched message ran inside the trace. */
  private final List<Boolean> dispatchedInTrace = new CopyOnWriteArrayList<>();

  private final InboundStreamConsumer consumer =
      new InboundStreamConsumer(
          redis,
          dispatcher,
          OutboxTraceHeadersTest.defaultProperties(),
          tracing,
          JsonMapper.builder().build());

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    when(redis.opsForStream()).thenReturn(stream);
    when(redis.execute(any(RedisCallback.class))).thenReturn(null);
    when(stream.pending(eq(STREAM), anyString(), any(Range.class), anyLong()))
        .thenReturn(new PendingMessages("permissions", List.of()));
    doAnswer(
            invocation -> {
              dispatchedInTrace.add(tracing.inTrace());
              return null;
            })
        .when(dispatcher)
        .dispatch(any());
  }

  @Test
  void acceptsTheHeadersOfTheEntryBeforeDispatching() {
    deliver(
        entry(
            "snippet-saved",
            "{\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\"}"));

    assertThat(tracing.continued)
        .containsExactly(
            new RecordingTracePropagation.Continued(
                "snippet-saved",
                Map.of("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01")));
    assertThat(dispatchedInTrace).containsExactly(true);
    verify(stream).acknowledge(eq(STREAM), eq("permissions"), any(RecordId.class));
  }

  @Test
  void processesAnEntryWithoutHeadersAsBefore() {
    deliver(entry("snippet-saved", null));

    assertThat(tracing.continued)
        .containsExactly(new RecordingTracePropagation.Continued("snippet-saved", Map.of()));
    assertThat(dispatchedInTrace).containsExactly(true);
    verify(stream).acknowledge(eq(STREAM), eq("permissions"), any(RecordId.class));
  }

  @Test
  void ignoresHeadersThatCannotBeRead() {
    deliver(entry("snippet-saved", "not json"), entry("snippet-saved", "[1,2]"));

    assertThat(tracing.continued)
        .extracting(RecordingTracePropagation.Continued::headers)
        .containsExactly(Map.of(), Map.of());
    assertThat(dispatchedInTrace).containsExactly(true, true);
  }

  @Test
  void namesTheTransactionAfterTheTypeOnlyWhenItLooksLikeOne() {
    deliver(entry("Snippet Saved\n", null));

    assertThat(tracing.continued)
        .extracting(RecordingTracePropagation.Continued::name)
        .containsExactly("other");
  }

  @Test
  void namesTheTransactionOtherWhenTheEntryHasNoType() {
    deliver(entry(null, null));

    assertThat(tracing.continued)
        .extracting(RecordingTracePropagation.Continued::name)
        .containsExactly("other");
  }

  @SafeVarargs
  @SuppressWarnings("unchecked")
  private void deliver(MapRecord<String, Object, Object>... records) {
    when(stream.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
        .thenReturn(List.of(records));
    consumer.poll();
  }

  private static MapRecord<String, Object, Object> entry(String type, String traceHeaders) {
    Map<Object, Object> fields = new HashMap<>();
    fields.put("id", java.util.UUID.randomUUID().toString());
    if (type != null) {
      fields.put("type", type);
    }
    fields.put("payload", "{}");
    if (traceHeaders != null) {
      fields.put("traceHeaders", traceHeaders);
    }
    return StreamRecords.newRecord().in(STREAM).withId(RecordId.autoGenerate()).ofMap(fields);
  }
}
