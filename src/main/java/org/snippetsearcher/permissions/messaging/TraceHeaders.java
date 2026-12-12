package org.snippetsearcher.permissions.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code traceHeaders} field of a stream entry: a JSON object of text values, written as is to
 * the outbox and the stream. Optional both ways: no headers is no field, and a field that cannot be
 * read is ignored, because a broken trace must never stop a message from being processed.
 */
final class TraceHeaders {

  private static final Logger LOGGER = LoggerFactory.getLogger(TraceHeaders.class);

  private TraceHeaders() {}

  /** The headers as JSON, or {@code null} if there are none. */
  static String toJson(ObjectMapper json, Map<String, String> headers) {
    if (headers == null || headers.isEmpty()) {
      return null;
    }
    try {
      return json.writeValueAsString(headers);
    } catch (JacksonException e) {
      LOGGER.warn("Trace headers cannot be serialized, the event goes without them", e);
      return null;
    }
  }

  /** The headers in the field, or an empty map if it is missing or is not a JSON object. */
  static Map<String, String> fromJson(ObjectMapper json, String field) {
    if (field == null || field.isBlank()) {
      return Map.of();
    }
    JsonNode node;
    try {
      node = json.readTree(field);
    } catch (JacksonException e) {
      LOGGER.warn("Ignoring trace headers that are not valid JSON: {}", e.getOriginalMessage());
      return Map.of();
    }
    if (node == null || !node.isObject()) {
      LOGGER.warn("Ignoring trace headers that are not a JSON object");
      return Map.of();
    }
    Map<String, String> headers = new LinkedHashMap<>();
    node.properties()
        .forEach(
            entry -> {
              if (entry.getValue().isString()) {
                headers.put(entry.getKey(), entry.getValue().asString());
              }
            });
    return headers;
  }
}
