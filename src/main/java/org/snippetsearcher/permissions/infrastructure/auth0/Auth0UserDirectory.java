package org.snippetsearcher.permissions.infrastructure.auth0;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.snippetsearcher.permissions.core.shared.BadRequestException;
import org.snippetsearcher.permissions.core.shared.DownstreamServiceException;
import org.snippetsearcher.permissions.core.users.DirectoryUser;
import org.snippetsearcher.permissions.core.users.UserDirectory;
import org.snippetsearcher.permissions.core.users.UserPage;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@link UserDirectory} on Auth0's Management API ({@code GET /api/v2/users}, search engine v3).
 *
 * <ul>
 *   <li>Asks only for {@code user_id} and {@code name}: nothing else of the profile leaves Auth0.
 *   <li>Each answer is reused for {@code auth0.management.search-cache-ttl} (30 s), per query,
 *       caller and page. The UI already debounces; this covers the same list loaded again.
 *   <li>A 429 or any other failure is a {@link DownstreamServiceException} (502), without retrying
 *       in the same request. A 401 also drops the token, so the next search gets a new one.
 *   <li>Auth0 pages through the first 1000 matches only: a page past that is a 400.
 * </ul>
 */
class Auth0UserDirectory implements UserDirectory {

  private static final Logger LOGGER = LoggerFactory.getLogger(Auth0UserDirectory.class);

  /** Auth0 doesn't page past the first 1000 matches. */
  static final int MAX_RESULTS = 1000;

  /** The cache is cleared when it gets this big; 30 s of searches never get near it. */
  private static final int MAX_CACHED_SEARCHES = 10_000;

  private final RestClient client;
  private final ManagementTokens tokens;
  private final Auth0Properties properties;
  private final Clock clock;
  private final Map<Search, Cached> cache = new ConcurrentHashMap<>();

  Auth0UserDirectory(
      RestClient client, ManagementTokens tokens, Auth0Properties properties, Clock clock) {
    this.client = client;
    this.tokens = tokens;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public UserPage search(String name, String excludedUserId, int page, int pageSize) {
    if ((long) (page + 1) * pageSize > MAX_RESULTS) {
      throw new BadRequestException(
          "Only the first " + MAX_RESULTS + " matches can be paged: refine the name");
    }
    Search search = new Search(name, excludedUserId, page, pageSize);
    Instant now = clock.instant();
    Cached cached = cache.get(search);
    if (cached != null && now.isBefore(cached.expiresAt())) {
      return cached.page();
    }
    UserPage result = fetch(search);
    if (cache.size() >= MAX_CACHED_SEARCHES) {
      cache.clear();
    }
    cache.put(search, new Cached(result, now.plus(properties.searchCacheTtl())));
    return result;
  }

  private UserPage fetch(Search search) {
    try {
      UsersResponse response =
          client
              .get()
              .uri(
                  builder ->
                      builder
                          .path("/api/v2/users")
                          .queryParam("q", "{q}")
                          .queryParam("search_engine", "v3")
                          .queryParam("include_totals", true)
                          .queryParam("fields", "user_id,name")
                          .queryParam("include_fields", true)
                          .queryParam("page", search.page())
                          .queryParam("per_page", search.pageSize())
                          .build(Map.of("q", SearchQuery.of(search.name(), search.excluded()))))
              .headers(headers -> headers.setBearerAuth(tokens.get()))
              .retrieve()
              .body(UsersResponse.class);
      if (response == null) {
        throw new DownstreamServiceException("Auth0 answered the user search without a body", null);
      }
      // Without what was typed: it is user input, and the line only says what happened.
      LOGGER.info(
          "users searched in Auth0, page={}, pageSize={}, count={}",
          search.page(),
          search.pageSize(),
          response.total());
      return new UserPage(
          response.total(),
          response.users().stream()
              .map(user -> new DirectoryUser(user.id(), user.name()))
              .toList());
    } catch (RestClientResponseException e) {
      if (e.getStatusCode().isSameCodeAs(HttpStatus.UNAUTHORIZED)) {
        tokens.invalidate();
      }
      throw new DownstreamServiceException(
          "Auth0 user search failed with " + e.getStatusCode().value(), e);
    } catch (RestClientException | IllegalStateException e) {
      throw new DownstreamServiceException("Auth0 user search failed", e);
    }
  }

  /** What identifies a search in the cache. */
  private record Search(String name, String excluded, int page, int pageSize) {}

  private record Cached(UserPage page, Instant expiresAt) {}

  /** What {@code GET /api/v2/users} answers with {@code include_totals=true}. */
  record UsersResponse(long total, List<User> users) {

    UsersResponse {
      users = users == null ? List.of() : users;
    }
  }

  /** A user, with only the fields asked for. */
  record User(@JsonProperty("user_id") String id, String name) {}
}
