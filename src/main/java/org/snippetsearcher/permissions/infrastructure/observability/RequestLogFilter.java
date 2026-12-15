package org.snippetsearcher.permissions.infrastructure.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Logs one line per request with its final status and duration: 5xx as error, 4xx as warning. The
 * query string is left out because it may carry data that shouldn't end up in the logs.
 *
 * <p>Besides the readable message, the line carries its data as fields of their own, so New Relic
 * can query them ({@code SELECT average(durationMs) FROM Log FACET route}): {@code method}, {@code
 * path}, {@code route} (the matched pattern), {@code status} and {@code durationMs}.
 *
 * <p>It runs right after {@link CorrelationIdFilter} and before Spring Security, so requests the
 * security chain rejects (401) are logged too, with their correlation id. The user id is another
 * matter: {@link UserMdcFilter} runs inside the security chain and takes it out of the log context
 * on the way back, before this line is written, so it is read from the request instead.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestLogFilter extends OncePerRequestFilter {

  private static final Logger LOGGER = LoggerFactory.getLogger(RequestLogFilter.class);

  /**
   * Health checks run every few seconds (Swarm, the proxy): logging them buries everything else.
   */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getRequestURI().startsWith("/actuator/health");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long start = System.nanoTime();
    boolean failed = true;
    try {
      chain.doFilter(request, response);
      failed = false;
    } finally {
      // An exception that escapes the chain only becomes a 500 later on, while the response still
      // says 200: log the status the client will actually get.
      int status = failed ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : response.getStatus();
      log(request, status, (System.nanoTime() - start) / 1_000_000);
    }
  }

  private static void log(HttpServletRequest request, int status, long millis) {
    Object userId = request.getAttribute(UserMdcFilter.REQUEST_ATTRIBUTE);
    if (userId != null) {
      MDC.put(UserMdcFilter.MDC_KEY, userId.toString());
    }
    try {
      write(request, status, millis);
    } finally {
      MDC.remove(UserMdcFilter.MDC_KEY);
    }
  }

  private static void write(HttpServletRequest request, int status, long millis) {
    Level level = status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO;
    LoggingEventBuilder line =
        LOGGER
            .atLevel(level)
            .addKeyValue("method", request.getMethod())
            .addKeyValue("path", request.getRequestURI())
            .addKeyValue("status", status)
            .addKeyValue("durationMs", millis);
    Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    if (route != null) {
      line = line.addKeyValue("route", route.toString());
    }
    line.log("{} {} -> {} ({} ms)", request.getMethod(), request.getRequestURI(), status, millis);
  }
}
