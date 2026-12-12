package org.snippetsearcher.permissions.messaging;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stands in for the APM agent: hands out fixed headers when asked, and records every trace that is
 * continued, flagging the work that runs inside one.
 */
class RecordingTracePropagation implements TracePropagation {

  record Continued(String name, Map<String, String> headers) {}

  private final Map<String, String> outgoing;
  private final ThreadLocal<Boolean> inTrace = ThreadLocal.withInitial(() -> false);
  final List<Continued> continued = new CopyOnWriteArrayList<>();

  RecordingTracePropagation(Map<String, String> outgoing) {
    this.outgoing = outgoing;
  }

  boolean inTrace() {
    return inTrace.get();
  }

  @Override
  public Map<String, String> currentHeaders() {
    return outgoing;
  }

  @Override
  public void continueTrace(String name, Map<String, String> headers, Runnable work) {
    continued.add(new Continued(name, Map.copyOf(headers)));
    inTrace.set(true);
    try {
      work.run();
    } finally {
      inTrace.set(false);
    }
  }
}
