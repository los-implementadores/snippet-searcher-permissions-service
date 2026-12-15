package org.snippetsearcher.permissions.messaging;

import org.slf4j.MDC;

/**
 * The line that closes the handling of a message, with how it ended ({@code outcome}) and how long
 * it took ({@code durationMs}) in the log context. Not as SLF4J key-value pairs: the New Relic
 * agent forwards the log context ({@code context.outcome}) and drops those.
 */
final class MessageOutcome {

  static final String HANDLED = "handled";
  static final String RETRY = "retry";
  static final String DEAD_LETTER = "dead-letter";

  static final String OUTCOME = "outcome";
  static final String DURATION_MS = "durationMs";

  private MessageOutcome() {}

  /** Runs {@code line}, which writes the log line, with both fields in the log context. */
  static void log(String outcome, long startNanos, Runnable line) {
    MDC.put(OUTCOME, outcome);
    MDC.put(DURATION_MS, String.valueOf((System.nanoTime() - startNanos) / 1_000_000));
    try {
      line.run();
    } finally {
      MDC.remove(OUTCOME);
      MDC.remove(DURATION_MS);
    }
  }
}
