package org.snippetsearcher.permissions.messaging;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Routes an inbound message to the handlers of its type, at most once per message id. A type can
 * have several handlers (in printscript, lint and format both react to {@code snippet-saved}): they
 * all run in the same transaction, and the id is recorded once, with their changes (and the events
 * they publish). A redelivered message (the producer or this service crashed before acknowledging
 * it) is skipped.
 *
 * <p>If one handler fails, the transaction rolls back and the whole message is retried, so the
 * handlers that had already run do it again: their results carry the revision they answer, so a
 * repeated one is harmless. Each handler reads and validates its own payload; one that does not
 * validate for any of them sends the message to the dead letter stream.
 *
 * <p>The inbound stream belongs to another service and carries types this one doesn't care about,
 * so messages of a type nobody here handles are ignored: they are acknowledged and never reach the
 * dead letter stream. A language service ({@link EventProperties#language()} set) also ignores the
 * messages of other languages.
 */
@Component
public class MessageDispatcher {

  private static final Logger LOGGER = LoggerFactory.getLogger(MessageDispatcher.class);
  private static final String LANGUAGE = "language";

  private final Map<String, List<MessageHandler<?>>> handlers;
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;
  private final Validator validator;
  private final String language;

  public MessageDispatcher(
      ObjectProvider<MessageHandler<?>> handlers,
      JdbcTemplate jdbc,
      ObjectMapper json,
      Validator validator,
      EventProperties properties) {
    this.handlers =
        handlers
            .orderedStream()
            .collect(
                Collectors.collectingAndThen(
                    Collectors.groupingBy(MessageHandler::type, Collectors.toUnmodifiableList()),
                    Map::copyOf));
    this.jdbc = jdbc;
    this.json = json;
    this.validator = validator;
    this.language = properties.language();
  }

  /**
   * Handles the message with every handler of its type, or ignores it if no handler knows its type
   * or it is of another language (only when this service has one).
   *
   * @throws UnprocessableMessageException if the payload is invalid for one of the handlers
   */
  @Transactional
  public void dispatch(EventMessage message) {
    List<MessageHandler<?>> typeHandlers = handlers.getOrDefault(message.type(), List.of());
    if (typeHandlers.isEmpty()) {
      LOGGER.debug("Ignoring {} {}: no handler", message.type(), message.id());
      return;
    }
    JsonNode payload = parse(message);
    if (!isOfThisLanguage(payload)) {
      LOGGER.debug(
          "Ignoring {} {}: language {}", message.type(), message.id(), payload.get(LANGUAGE));
      return;
    }
    if (alreadyProcessed(message.id())) {
      LOGGER.info("Skipping {} {}: already processed", message.type(), message.id());
      return;
    }
    LOGGER.info("Handling {} {}", message.type(), message.id());
    long start = System.nanoTime();
    // Every payload is read and validated before any handler runs: an invalid one goes to the dead
    // letter stream without the others having called anything outside the transaction.
    List<Runnable> handling =
        typeHandlers.stream().map(handler -> prepare(handler, message, payload)).toList();
    handling.forEach(Runnable::run);
    jdbc.update(
        "INSERT INTO processed_message (message_id, processed_at) VALUES (?, ?)",
        message.id(),
        OffsetDateTime.now(ZoneOffset.UTC));
    LOGGER
        .atInfo()
        .addKeyValue("outcome", "handled")
        .addKeyValue("durationMs", (System.nanoTime() - start) / 1_000_000)
        .log("Handled {} {}", message.type(), message.id());
  }

  /**
   * A service without a language handles everything. In a language service, a message without a
   * {@code language} is not ignored: every message of a type handled there has one, so its absence
   * is a broken payload, which validation sends to the dead letter stream.
   */
  private boolean isOfThisLanguage(JsonNode payload) {
    if (language == null || language.isBlank()) {
      return true;
    }
    JsonNode value = payload.get(LANGUAGE);
    return value == null || value.isNull() || language.equalsIgnoreCase(value.asString());
  }

  private boolean alreadyProcessed(String messageId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM processed_message WHERE message_id = ?",
            Integer.class,
            messageId);
    return count != null && count > 0;
  }

  private JsonNode parse(EventMessage message) {
    if (message.payload() == null) {
      throw new UnprocessableMessageException("Message " + message.id() + " has no payload");
    }
    try {
      JsonNode payload = json.readTree(message.payload());
      if (!payload.isObject()) {
        throw new UnprocessableMessageException(
            "Payload of message " + message.id() + " is not a JSON object");
      }
      return payload;
    } catch (JacksonException e) {
      throw new UnprocessableMessageException(
          "Payload of message " + message.id() + " is not valid JSON", e);
    }
  }

  private <T> Runnable prepare(MessageHandler<T> handler, EventMessage message, JsonNode payload) {
    T value = read(message, payload, handler.payloadType());
    return () -> handler.handle(value);
  }

  private <T> T read(EventMessage message, JsonNode node, Class<T> payloadType) {
    T payload;
    try {
      payload = json.treeToValue(node, payloadType);
    } catch (JacksonException e) {
      throw new UnprocessableMessageException(
          "Payload of message " + message.id() + " is not a valid " + message.type(), e);
    }
    Set<ConstraintViolation<T>> violations = validator.validate(payload);
    if (!violations.isEmpty()) {
      throw new UnprocessableMessageException(
          "Payload of message "
              + message.id()
              + " is invalid: "
              + violations.stream()
                  .map(v -> v.getPropertyPath() + " " + v.getMessage())
                  .sorted()
                  .collect(Collectors.joining(", ")));
    }
    return payload;
  }
}
