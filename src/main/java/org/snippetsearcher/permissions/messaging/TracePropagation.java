package org.snippetsearcher.permissions.messaging;

import java.util.Map;

/**
 * Carries a distributed trace across the streams, so a flow that hops from one service to another
 * and back (snippets → printscript → snippets) is one trace in the APM instead of one transaction
 * per service. The producer stores the headers of the transaction that caused an event next to it,
 * and the consumer joins them before handling the message (issue #29).
 *
 * <p>A port: the APM agent lives in {@code infrastructure/observability}, so this package stays
 * generic plumbing. Without an agent the headers are empty and the work just runs.
 */
public interface TracePropagation {

  /** Propagates nothing: no headers out, and the work runs as is. */
  TracePropagation NONE =
      new TracePropagation() {
        @Override
        public Map<String, String> currentHeaders() {
          return Map.of();
        }

        @Override
        public void continueTrace(String name, Map<String, String> headers, Runnable work) {
          work.run();
        }
      };

  /**
   * The headers that link a message to the transaction running on this thread, or an empty map if
   * there is none (no agent, or not inside a transaction).
   */
  Map<String, String> currentHeaders();

  /**
   * Runs the work as its own transaction, named after what it handles, joined to the trace of the
   * headers. Empty headers (an old producer, no agent on the other side) start a new trace.
   */
  void continueTrace(String name, Map<String, String> headers, Runnable work);
}
