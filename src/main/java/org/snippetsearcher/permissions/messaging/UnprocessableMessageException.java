package org.snippetsearcher.permissions.messaging;

/**
 * The message can never be processed, however many times it is retried: its payload is not JSON or
 * doesn't match what its handler expects. It goes straight to the dead letter stream.
 */
public class UnprocessableMessageException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public UnprocessableMessageException(String message) {
    super(message);
  }

  public UnprocessableMessageException(String message, Throwable cause) {
    super(message, cause);
  }
}
