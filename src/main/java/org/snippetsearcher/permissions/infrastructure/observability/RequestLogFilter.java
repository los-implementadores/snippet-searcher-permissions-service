package org.snippetsearcher.permissions.infrastructure.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Logs one line per request with its final status and duration: 5xx as error, 4xx as warning. The
 * query string is left out because it may carry data that shouldn't end up in the logs.
 *
 * <p>Besides the readable message, the line carries its data as fields of their own, in the log
 * context so New Relic can query them ({@code SELECT average(numeric(context.durationMs)) FROM Log
 * FACET context.route}): {@code method}, {@code path}, {@code route} (the matched pattern), {@code
 * status} and {@code durationMs}.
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
    Map<String, String> fields = fields(request, status, millis);
    fields.forEach(MDC::put);
    try {
      LOGGER
          .atLevel(status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO)
          .log("{} {} -> {} ({} ms)", request.getMethod(), request.getRequestURI(), status, millis);
    } finally {
      fields.keySet().forEach(MDC::remove);
    }
  }

  /**
   * The data of the line. It goes in the log context and not as SLF4J key-value pairs: the New
   * Relic agent forwards the log context (as {@code context.route}) and drops key-value pairs. The
   * log context only holds text, so numbers are read with {@code numeric()}.
   */
  private static Map<String, String> fields(HttpServletRequest request, int status, long millis) {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("method", request.getMethod());
    fields.put("path", request.getRequestURI());
    fields.put("status", String.valueOf(status));
    fields.put("durationMs", String.valueOf(millis));
    Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    if (route != null) {
      fields.put("route", route.toString());
    }
    Object userId = request.getAttribute(UserMdcFilter.REQUEST_ATTRIBUTE);
    if (userId != null) {
      fields.put(UserMdcFilter.MDC_KEY, userId.toString());
    }
    return fields;
  }
}
