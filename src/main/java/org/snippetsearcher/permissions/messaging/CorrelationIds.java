package org.snippetsearcher.permissions.messaging;

import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * The correlation id travels with every event, so a flow can be followed across services: the logs
 * of the HTTP request in another service that caused an event and the logs of the handler that
 * processed it here share it. While a message is handled its id is in the MDC (the same key the
 * HTTP filter uses), and the events it causes inherit it.
 */
final class CorrelationIds {

  static final String MDC_KEY = "correlationId";

  /** Same format the HTTP filter accepts: keeps arbitrary text (line breaks) out of the logs. */
  private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  private CorrelationIds() {}

  /** The id of the flow being handled on this thread, or a new one if there is none. */
  static String currentOrNew() {
    return orNew(MDC.get(MDC_KEY));
  }

  static String orNew(String correlationId) {
    return isValid(correlationId) ? correlationId : UUID.randomUUID().toString();
  }

  /**
   * The correlation id a message is processed with. One that arrives without it uses its message
   * id, so every attempt (and the dead letter) of that message logs the same id.
   */
  static String of(EventMessage message) {
    if (isValid(message.correlationId())) {
      return message.correlationId();
    }
    return orNew(message.id());
  }

  private static boolean isValid(String correlationId) {
    return correlationId != null && VALID.matcher(correlationId).matches();
  }

  /** Runs the action with the given id in the MDC, and restores whatever was there afterwards. */
  static void with(String correlationId, Runnable action) {
    String previous = MDC.get(MDC_KEY);
    MDC.put(MDC_KEY, orNew(correlationId));
    try {
      action.run();
    } finally {
      if (previous == null) {
        MDC.remove(MDC_KEY);
      } else {
        MDC.put(MDC_KEY, previous);
      }
    }
  }
}
