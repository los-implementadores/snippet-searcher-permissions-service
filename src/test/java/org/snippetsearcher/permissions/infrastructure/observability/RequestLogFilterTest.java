package org.snippetsearcher.permissions.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RequestLogFilterTest {

  private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLogFilter.class);
  private final ListAppender<ILoggingEvent> logged = new MdcKeepingAppender();

  @Autowired private MockMvc mvc;

  @BeforeEach
  void captureTheRequestLog() {
    logged.start();
    logger.addAppender(logged);
  }

  @AfterEach
  void stopCapturing() {
    logger.detachAppender(logged);
  }

  @Test
  void logsOneLineWithTheRequestDataAsFieldsAndTheUser() throws Exception {
    mvc.perform(get("/test/log-context").with(jwt().jwt(token -> token.subject("auth0|ana"))))
        .andExpect(status().isOk());

    assertThat(logged.list)
        .singleElement()
        .satisfies(
            line -> {
              assertThat(line.getLevel()).isEqualTo(Level.INFO);
              assertThat(line.getFormattedMessage())
                  .matches("GET /test/log-context -> 200 \\(\\d+ ms\\)");
              assertThat(line.getMDCPropertyMap())
                  .containsEntry(UserMdcFilter.MDC_KEY, "auth0|ana");
              assertThat(fields(line))
                  .containsEntry("method", "GET")
                  .containsEntry("path", "/test/log-context")
                  .containsEntry("route", "/test/log-context")
                  .containsEntry("status", 200)
                  .hasEntrySatisfying(
                      "durationMs", duration -> assertThat(duration).isInstanceOf(Long.class));
            });
  }

  @Test
  void logsARejectedRequestAsAWarningWithoutRoute() throws Exception {
    mvc.perform(get("/test/log-context")).andExpect(status().isUnauthorized());

    assertThat(logged.list)
        .singleElement()
        .satisfies(
            line -> {
              assertThat(line.getLevel()).isEqualTo(Level.WARN);
              assertThat(fields(line)).containsEntry("status", 401).doesNotContainKey("route");
            });
  }

  private static Map<String, Object> fields(ILoggingEvent line) {
    Map<String, Object> fields = new HashMap<>();
    line.getKeyValuePairs().forEach(pair -> fields.put(pair.key, pair.value));
    return fields;
  }

  /**
   * Logback reads the MDC of an event lazily, and by the time the test looks the request is over:
   * this one reads it when the line is written.
   */
  private static final class MdcKeepingAppender extends ListAppender<ILoggingEvent> {

    @Override
    protected void append(ILoggingEvent event) {
      event.prepareForDeferredProcessing();
      super.append(event);
    }
  }
}
