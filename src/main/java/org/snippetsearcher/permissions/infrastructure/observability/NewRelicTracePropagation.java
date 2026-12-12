package org.snippetsearcher.permissions.infrastructure.observability;

import com.newrelic.api.agent.ConcurrentHashMapHeaders;
import com.newrelic.api.agent.HeaderType;
import com.newrelic.api.agent.NewRelic;
import com.newrelic.api.agent.Trace;
import com.newrelic.api.agent.Transaction;
import com.newrelic.api.agent.TransactionNamePriority;
import com.newrelic.api.agent.TransportType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.snippetsearcher.permissions.messaging.TracePropagation;
import org.springframework.stereotype.Component;

/**
 * Distributed tracing over Redis Streams with the New Relic agent: the W3C ({@code traceparent},
 * {@code tracestate}) and {@code newrelic} headers of the current transaction go out with each
 * event, and each inbound message is a transaction of its own that accepts them, with {@link
 * TransportType#Other} because Redis is not a transport the agent knows.
 *
 * <p>Without the agent ({@code NEW_RELIC_AGENT_ENABLED=false}, tests, local runs) the API is a
 * no-op: no headers go out, and {@code @Trace} does nothing.
 */
@Component
public class NewRelicTracePropagation implements TracePropagation {

  static final String CATEGORY = "Message";

  @Override
  public Map<String, String> currentHeaders() {
    ConcurrentHashMapHeaders headers = ConcurrentHashMapHeaders.build(HeaderType.MESSAGE);
    NewRelic.getAgent().getTransaction().insertDistributedTraceHeaders(headers);
    return flatten(headers.getMapCopy());
  }

  /** A stream field holds one value per header: the first one, and headers without values out. */
  static Map<String, String> flatten(Map<String, List<String>> headers) {
    Map<String, String> flat = new HashMap<>();
    headers.forEach(
        (name, values) -> {
          if (values != null && !values.isEmpty()) {
            flat.put(name, values.get(0));
          }
        });
    return flat;
  }

  /**
   * {@code dispatcher = true} starts a transaction if this thread is not in one, and it ends when
   * this method returns: one transaction per message, so each one accepts its own headers (the
   * agent accepts them once per transaction). That holds because the consumer polls from
   * {@code @Scheduled}, which the agent (9.5.0) does not instrument: there is no spring-scheduling
   * module, and the Redis (Lettuce) one only adds segments to a transaction that already exists. If
   * a future agent wrapped each poll in a transaction, this would become a segment of it; the fix
   * then is to run the work on a thread of its own, where there is no transaction yet.
   *
   * <p>{@code @Trace} is woven into the bytecode by the agent, not a Spring proxy, so it applies
   * however the method is called.
   */
  @Override
  @Trace(dispatcher = true)
  public void continueTrace(String name, Map<String, String> headers, Runnable work) {
    Transaction transaction = NewRelic.getAgent().getTransaction();
    transaction.setTransactionName(TransactionNamePriority.CUSTOM_HIGH, true, CATEGORY, name);
    if (!headers.isEmpty()) {
      transaction.acceptDistributedTraceHeaders(
          TransportType.Other,
          ConcurrentHashMapHeaders.buildFromFlatMap(HeaderType.MESSAGE, headers));
    }
    work.run();
  }
}
