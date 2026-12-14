package org.snippetsearcher.permissions.infrastructure.auth0;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The Management API token, from the client credentials grant. It is asked for only when there is
 * none or the current one is about to expire ({@code expires_in}, minus a margin): it lasts 24 h by
 * default, and Auth0 limits how many tokens a tenant can get.
 *
 * <p>A lock, not {@code synchronized}: on Java 21 a virtual thread that blocks inside {@code
 * synchronized} pins its carrier thread.
 */
class ManagementTokens {

  private static final Logger LOGGER = LoggerFactory.getLogger(ManagementTokens.class);

  private final RestClient client;
  private final Auth0Properties properties;
  private final Clock clock;
  private final ReentrantLock lock = new ReentrantLock();

  private volatile Token current;

  ManagementTokens(RestClient client, Auth0Properties properties, Clock clock) {
    this.client = client;
    this.properties = properties;
    this.clock = clock;
  }

  /** A token that is valid for at least the renewal margin. */
  String get() {
    Token token = current;
    if (token != null && token.isFresh(clock.instant())) {
      return token.value();
    }
    lock.lock();
    try {
      token = current;
      if (token == null || !token.isFresh(clock.instant())) {
        token = fetch();
        current = token;
      }
      return token.value();
    } finally {
      lock.unlock();
    }
  }

  /** Drops the token: Auth0 rejected it (revoked, or the application changed). */
  void invalidate() {
    current = null;
  }

  private Token fetch() {
    TokenResponse response =
        client
            .post()
            .uri("/oauth/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            // A String, so it goes with Content-Length instead of chunked.
            .body(
                form(
                    Map.of(
                        "grant_type", "client_credentials",
                        "client_id", properties.clientId(),
                        "client_secret", properties.clientSecret(),
                        "audience", properties.audience())))
            .retrieve()
            .body(TokenResponse.class);
    if (response == null || response.accessToken() == null) {
      throw new IllegalStateException("Auth0 answered the token request without a token");
    }
    Instant renewAt =
        clock.instant().plusSeconds(response.expiresIn()).minus(properties.tokenRenewalMargin());
    LOGGER.info("Auth0 management token obtained, expiresInSeconds={}", response.expiresIn());
    return new Token(response.accessToken(), renewAt);
  }

  private static String form(Map<String, String> fields) {
    return fields.entrySet().stream()
        .map(
            field ->
                URLEncoder.encode(field.getKey(), StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  /** The token and when to stop using it. */
  private record Token(String value, Instant renewAt) {

    boolean isFresh(Instant now) {
      return now.isBefore(renewAt);
    }
  }

  /** What {@code POST /oauth/token} answers. */
  record TokenResponse(
      @JsonProperty("access_token") String accessToken,
      @JsonProperty("expires_in") long expiresIn) {}
}
