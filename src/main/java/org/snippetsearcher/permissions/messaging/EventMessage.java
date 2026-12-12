package org.snippetsearcher.permissions.messaging;

import java.util.HashMap;
import java.util.Map;

/**
 * One entry of a stream. Every entry has the same four fields, whatever its type, and an optional
 * fifth:
 *
 * <ul>
 *   <li>{@code id}: unique per message. A message sent twice keeps its id, so it is processed once
 *   <li>{@code type}: what happened or what is asked, e.g. {@code snippet-saved}
 *   <li>{@code correlationId}: follows one flow across services, for the logs
 *   <li>{@code payload}: the data, as JSON
 *   <li>{@code traceHeaders}: optional, the distributed trace headers of the transaction that
 *       published it, as a JSON object (see {@link TracePropagation}). Missing when the producer
 *       has no APM agent or predates it
 * </ul>
 */
public record EventMessage(
    String id, String type, String correlationId, String payload, String traceHeaders) {

  static final String ID = "id";
  static final String TYPE = "type";
  static final String CORRELATION_ID = "correlationId";
  static final String PAYLOAD = "payload";
  static final String TRACE_HEADERS = "traceHeaders";

  /** A message without trace headers. */
  public EventMessage(String id, String type, String correlationId, String payload) {
    this(id, type, correlationId, payload, null);
  }

  /**
   * Reads a stream entry. An entry without an id falls back to its stream entry id, which still
   * deduplicates redeliveries of that same entry.
   */
  static EventMessage fromFields(Map<?, ?> fields, String entryId) {
    String id = text(fields, ID);
    return new EventMessage(
        id == null ? entryId : id,
        text(fields, TYPE),
        text(fields, CORRELATION_ID),
        text(fields, PAYLOAD),
        text(fields, TRACE_HEADERS));
  }

  Map<String, String> toFields() {
    Map<String, String> fields = new HashMap<>();
    fields.put(ID, id);
    fields.put(TYPE, type);
    fields.put(PAYLOAD, payload);
    if (correlationId != null) {
      fields.put(CORRELATION_ID, correlationId);
    }
    if (traceHeaders != null) {
      fields.put(TRACE_HEADERS, traceHeaders);
    }
    return fields;
  }

  private static String text(Map<?, ?> fields, String name) {
    Object value = fields.get(name);
    return value == null ? null : value.toString();
  }
}
