package org.snippetsearcher.permissions.messaging;

import java.util.function.Consumer;

/**
 * Handles one message type of the inbound stream (for example {@code snippets.out}). Register a
 * bean per type and feature; a type can have several (in printscript, lint and format both handle
 * {@code snippet-saved}). {@link MessageDispatcher} routes each message to every handler of its
 * type, inside one transaction, with the message's correlation id in the MDC. A handler that
 * publishes a result calls {@link EventPublisher} in that same transaction.
 *
 * <p>The handler only sees messages of this service's language, if it has one ({@link
 * EventProperties#language()}), and each message at most once (redeliveries are skipped). Throwing
 * makes the message be retried; an invalid payload goes to the dead letter stream without retries.
 *
 * @param <T> payload type, deserialized from the message JSON and validated with Bean Validation
 */
public interface MessageHandler<T> {

  /** The message type it handles, e.g. {@code snippet-saved}. */
  String type();

  Class<T> payloadType();

  void handle(T payload);

  static <T> MessageHandler<T> of(String type, Class<T> payloadType, Consumer<T> action) {
    return new MessageHandler<>() {
      @Override
      public String type() {
        return type;
      }

      @Override
      public Class<T> payloadType() {
        return payloadType;
      }

      @Override
      public void handle(T payload) {
        action.accept(payload);
      }
    };
  }
}
