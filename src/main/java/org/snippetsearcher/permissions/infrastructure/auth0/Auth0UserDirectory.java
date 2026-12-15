package org.snippetsearcher.permissions.infrastructure.auth0;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 *   <li>The search lists only the users of {@code auth0.management.connections}, the environment's:
 *       dev and prod share the tenant. A lookup by id doesn't filter: its ids are already the
 *       environment's, the snippets' authors.
 *   <li>Each answer is reused for {@code auth0.management.search-cache-ttl} (30 s), per query,
 *       caller and page. The UI already debounces; this covers the same list loaded again.
 *   <li>A 429 or any other failure is a {@link DownstreamServiceException} (502), without retrying
 *       in the same request. A 401 also drops the token, so the next search gets a new one.
 *   <li>Auth0 pages through the first 1000 matches only: a page past that is a 400.
 *   <li>A lookup by id asks Auth0 only for the ids it doesn't have, all in one search, and keeps
 *       each name for {@code auth0.management.name-cache-ttl} (10 min): a list of snippets loaded
 *       again doesn't reach Auth0. An id not found is asked again after {@code search-cache-ttl}:
 *       Auth0's index can lag behind a user who just signed up.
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
  private final Map<String, CachedName> names = new ConcurrentHashMap<>();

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

  @Override
  public List<DirectoryUser> findByIds(Set<String> ids) {
    Instant now = clock.instant();
    List<DirectoryUser> found = new ArrayList<>();
    Set<String> missing = new LinkedHashSet<>();
    for (String id : ids) {
      CachedName cached = names.get(id);
      if (cached == null || !now.isBefore(cached.expiresAt())) {
        missing.add(id);
      } else if (cached.name() != null) {
        found.add(new DirectoryUser(id, cached.name()));
      }
    }
    if (missing.isEmpty()) {
      return found;
    }
    Map<String, String> fetched = fetchNames(missing);
    if (names.size() >= MAX_CACHED_SEARCHES) {
      names.clear();
    }
    for (String id : missing) {
      String name = fetched.get(id);
      Duration ttl = name == null ? properties.searchCacheTtl() : properties.nameCacheTtl();
      names.put(id, new CachedName(name, now.plus(ttl)));
      if (name != null) {
        found.add(new DirectoryUser(id, name));
      }
    }
    return found;
  }

  private UserPage fetch(Search search) {
    UsersResponse response =
        query(
            SearchQuery.of(search.name(), search.excluded(), properties.connections()),
            search.page(),
            search.pageSize());
    // Without what was typed: it is user input, and the line only says what happened.
    LOGGER.info(
        "users searched in Auth0, page={}, pageSize={}, count={}",
        search.page(),
        search.pageSize(),
        response.total());
    return new UserPage(
        response.total(),
        response.users().stream().map(user -> new DirectoryUser(user.id(), user.name())).toList());
  }

  /** The name of each id Auth0 knows. */
  private Map<String, String> fetchNames(Set<String> ids) {
    UsersResponse response = query(SearchQuery.ofIds(ids), 0, ids.size());
    Map<String, String> fetched = new HashMap<>();
    response.users().stream()
        .filter(user -> user.id() != null && user.name() != null)
        .forEach(user -> fetched.put(user.id(), user.name()));
    LOGGER.info("users looked up in Auth0, asked={}, found={}", ids.size(), fetched.size());
    return fetched;
  }

  private UsersResponse query(String query, int page, int perPage) {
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
                          .queryParam("page", page)
                          .queryParam("per_page", perPage)
                          .build(Map.of("q", query)))
              .headers(headers -> headers.setBearerAuth(tokens.get()))
              .retrieve()
              .body(UsersResponse.class);
      if (response == null) {
        throw new DownstreamServiceException("Auth0 answered the user search without a body", null);
      }
      return response;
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

  /** A looked-up name; {@code null} when Auth0 didn't find the id. */
  private record CachedName(String name, Instant expiresAt) {}

  /** What {@code GET /api/v2/users} answers with {@code include_totals=true}. */
  record UsersResponse(long total, List<User> users) {

    UsersResponse {
      users = users == null ? List.of() : users;
    }
  }

  /** A user, with only the fields asked for. */
  record User(@JsonProperty("user_id") String id, String name) {}
}
