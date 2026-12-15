package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

class MessageOutcomeTest {

  private final Logger logger = (Logger) LoggerFactory.getLogger(MessageOutcomeTest.class);

  @Test
  void writesTheLineWithTheOutcomeAndTheDurationInTheLogContext() {
    ListAppender<ILoggingEvent> logged = new MdcKeepingAppender();
    logged.start();
    logger.addAppender(logged);
    try {
      MessageOutcome.log(MessageOutcome.RETRY, System.nanoTime(), () -> logger.warn("Failed"));
    } finally {
      logger.detachAppender(logged);
    }

    assertThat(logged.list)
        .singleElement()
        .satisfies(
            line ->
                assertThat(line.getMDCPropertyMap())
                    .containsEntry(MessageOutcome.OUTCOME, "retry")
                    .hasEntrySatisfying(
                        MessageOutcome.DURATION_MS,
                        duration -> assertThat(duration).matches("\\d+")));
    assertThat(MDC.get(MessageOutcome.OUTCOME)).isNull();
    assertThat(MDC.get(MessageOutcome.DURATION_MS)).isNull();
  }

  /** Logback reads the MDC of an event lazily: this one reads it when the line is written. */
  private static final class MdcKeepingAppender extends ListAppender<ILoggingEvent> {

    @Override
    protected void append(ILoggingEvent event) {
      event.prepareForDeferredProcessing();
      super.append(event);
    }
  }
}
