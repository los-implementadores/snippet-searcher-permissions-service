package org.snippetsearcher.permissions;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A fake of Auth0's Management API, on a random local port: {@code POST /oauth/token} and {@code
 * GET /api/v2/users}. It records what it gets and answers what the test sets. The tests never call
 * the real tenant.
 */
public final class FakeManagementApi implements AutoCloseable {

  private final HttpServer server;
  private final List<Map<String, String>> searches = new CopyOnWriteArrayList<>();
  private final List<String> rawQueries = new CopyOnWriteArrayList<>();
  private final List<String> tokenRequests = new CopyOnWriteArrayList<>();
  private final List<String> authorizations = new CopyOnWriteArrayList<>();

  private volatile long expiresIn = 86_400;
  private volatile int searchStatus = 200;
  private volatile String searchBody =
      "{\"start\":0,\"limit\":10,\"length\":0,\"total\":0,\"users\":[]}";

  public FakeManagementApi() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    server.createContext("/oauth/token", this::token);
    server.createContext("/api/v2/users", this::users);
    server.start();
  }

  public URI url() {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
  }

  /** How long the next tokens last, in seconds. */
  public void tokensExpireIn(long seconds) {
    expiresIn = seconds;
  }

  /** What the next searches answer. */
  public void answerSearches(int status, String body) {
    searchStatus = status;
    searchBody = body;
  }

  /** The query parameters of each search, decoded. */
  public List<Map<String, String>> searches() {
    return List.copyOf(searches);
  }

  /** The query string of each search, as it came on the wire. */
  public List<String> rawQueries() {
    return List.copyOf(rawQueries);
  }

  /** The body of each token request. */
  public List<String> tokenRequests() {
    return List.copyOf(tokenRequests);
  }

  /** The Authorization header of each search. */
  public List<String> authorizations() {
    return List.copyOf(authorizations);
  }

  public void reset() {
    searches.clear();
    rawQueries.clear();
    tokenRequests.clear();
    authorizations.clear();
    expiresIn = 86_400;
    answerSearches(200, "{\"start\":0,\"limit\":10,\"length\":0,\"total\":0,\"users\":[]}");
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void token(HttpExchange exchange) throws IOException {
    tokenRequests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    String token = "token-" + tokenRequests.size();
    respond(
        exchange,
        200,
        "{\"access_token\":\""
            + token
            + "\",\"token_type\":\"Bearer\",\"expires_in\":"
            + expiresIn
            + "}");
  }

  private void users(HttpExchange exchange) throws IOException {
    rawQueries.add(exchange.getRequestURI().getRawQuery());
    searches.add(query(exchange.getRequestURI().getRawQuery()));
    authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
    respond(exchange, searchStatus, searchBody);
  }

  private static Map<String, String> query(String raw) {
    Map<String, String> params = new LinkedHashMap<>();
    for (String pair : raw.split("&")) {
      int equals = pair.indexOf('=');
      params.put(
          URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
          URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
    }
    return params;
  }

  private static void respond(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
