package org.snippetsearcher.permissions.infrastructure.auth0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.snippetsearcher.permissions.FakeManagementApi;
import org.snippetsearcher.permissions.core.shared.BadRequestException;
import org.snippetsearcher.permissions.core.shared.DownstreamServiceException;
import org.snippetsearcher.permissions.core.users.DirectoryUser;
import org.snippetsearcher.permissions.core.users.UserPage;
import org.springframework.web.client.RestClient;

/** The adapter against a fake Management API: the query, the mapping and both caches. */
class Auth0UserDirectoryTest {

  private static final String CALLER = "auth0|caller";

  private final FakeManagementApi auth0 = new FakeManagementApi();
  private final MutableClock clock = new MutableClock();
  private Auth0UserDirectory directory;

  @BeforeEach
  void setUp() {
    directory = directoryFor(List.of());
  }

  /** The adapter for an environment whose users are in these connections (none: any). */
  private Auth0UserDirectory directoryFor(List<String> connections) {
    Auth0Properties properties =
        new Auth0Properties(
            auth0.url(),
            "client-id",
            "client-secret",
            "https://tenant.test/api/v2/",
            Duration.ofMinutes(5),
            Duration.ofSeconds(30),
            Duration.ofMinutes(10),
            connections);
    RestClient client = RestClient.builder().baseUrl(auth0.url().toString()).build();
    return new Auth0UserDirectory(
        client, new ManagementTokens(client, properties, clock), properties, clock);
  }

  @AfterEach
  void tearDown() {
    auth0.close();
  }

  @Test
  void asksForAPrefixWithoutTheCallerAndOnlyIdAndName() {
    directory.search("ana p", CALLER, 2, 5);

    assertThat(auth0.searches())
        .singleElement()
        .isEqualTo(
            Map.of(
                "q", "name:ana\\ p* AND NOT user_id:\"auth0|caller\"",
                "search_engine", "v3",
                "include_totals", "true",
                "fields", "user_id,name",
                "include_fields", "true",
                "page", "2",
                "per_page", "5"));
    // Encoded strictly: Auth0 decodes it before searching.
    assertThat(auth0.rawQueries().getFirst())
        .contains("q=name%3Aana%5C%20p%2A%20AND%20NOT%20user_id%3A%22auth0%7Ccaller%22");
  }

  @Test
  void searchesOnlyTheUsersOfTheEnvironmentsConnections() {
    directoryFor(List.of("snippet-searcher-prod")).search("ana", CALLER, 0, 10);

    assertThat(auth0.searches().getFirst().get("q"))
        .isEqualTo(
            "name:ana* AND NOT user_id:\"auth0|caller\""
                + " AND (identities.connection:\"snippet-searcher-prod\")");
  }

  @Test
  void escapesWhatTheUserTyped() {
    directory.search("a:b*", CALLER, 0, 10);

    assertThat(auth0.searches().getFirst().get("q")).startsWith("name:a\\:b\\** AND");
  }

  @Test
  void mapsTheTotalAndTheUsers() {
    auth0.answerSearches(
        200,
        """
        {"start":0,"limit":2,"length":2,"total":7,"users":[
          {"user_id":"auth0|ana","name":"Ana Pérez"},
          {"user_id":"google-oauth2|beto","name":"Beto"}]}
        """);

    UserPage page = directory.search("", CALLER, 0, 2);

    assertThat(page.count()).isEqualTo(7);
    assertThat(page.users())
        .containsExactly(
            new DirectoryUser("auth0|ana", "Ana Pérez"),
            new DirectoryUser("google-oauth2|beto", "Beto"));
  }

  @Test
  void asksForTheTokenWithClientCredentials() {
    directory.search("", CALLER, 0, 10);

    assertThat(auth0.tokenRequests())
        .singleElement()
        .satisfies(
            body ->
                assertThat(body)
                    .contains("grant_type=client_credentials")
                    .contains("client_id=client-id")
                    .contains("client_secret=client-secret")
                    .contains("audience=https%3A%2F%2Ftenant.test%2Fapi%2Fv2%2F"));
    assertThat(auth0.authorizations()).containsExactly("Bearer token-1");
  }

  @Test
  void usesOneTokenForManySearches() {
    for (int page = 0; page < 5; page++) {
      directory.search("ana", CALLER, page, 10);
    }

    assertThat(auth0.searches()).hasSize(5);
    assertThat(auth0.tokenRequests()).hasSize(1);
    assertThat(auth0.authorizations()).containsOnly("Bearer token-1");
  }

  @Test
  void renewsTheTokenCloseToItsExpiry() {
    auth0.tokensExpireIn(3600);
    directory.search("a", CALLER, 0, 10);

    clock.advance(Duration.ofMinutes(54));
    directory.search("b", CALLER, 0, 10);
    assertThat(auth0.tokenRequests()).hasSize(1);

    clock.advance(Duration.ofMinutes(1));
    directory.search("c", CALLER, 0, 10);
    assertThat(auth0.tokenRequests()).hasSize(2);
    assertThat(auth0.authorizations())
        .containsExactly("Bearer token-1", "Bearer token-1", "Bearer token-2");
  }

  @Test
  void reusesASearchFor30Seconds() {
    directory.search("ana", CALLER, 0, 10);
    clock.advance(Duration.ofSeconds(29));
    directory.search("ana", CALLER, 0, 10);
    assertThat(auth0.searches()).hasSize(1);

    directory.search("ana", CALLER, 1, 10);
    directory.search("ana", "auth0|other", 0, 10);
    assertThat(auth0.searches()).hasSize(3);

    clock.advance(Duration.ofSeconds(1));
    directory.search("ana", CALLER, 0, 10);
    assertThat(auth0.searches()).hasSize(4);
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 500, 503})
  void aRateLimitOrAFailureIsADownstreamError(int status) {
    auth0.answerSearches(status, "{\"statusCode\":" + status + "}");

    assertThatThrownBy(() -> directory.search("ana", CALLER, 0, 10))
        .isInstanceOf(DownstreamServiceException.class)
        .hasMessageContaining(String.valueOf(status));
    assertThat(auth0.searches()).hasSize(1);
  }

  @Test
  void aFailureIsNotCached() {
    auth0.answerSearches(503, "{}");
    assertThatThrownBy(() -> directory.search("ana", CALLER, 0, 10))
        .isInstanceOf(DownstreamServiceException.class);

    auth0.answerSearches(200, "{\"total\":0,\"users\":[]}");
    assertThat(directory.search("ana", CALLER, 0, 10).count()).isZero();
  }

  @Test
  void aRejectedTokenIsDroppedForTheNextSearch() {
    auth0.answerSearches(401, "{\"statusCode\":401}");
    assertThatThrownBy(() -> directory.search("ana", CALLER, 0, 10))
        .isInstanceOf(DownstreamServiceException.class);

    auth0.answerSearches(200, "{\"total\":0,\"users\":[]}");
    directory.search("ana", CALLER, 0, 10);

    assertThat(auth0.tokenRequests()).hasSize(2);
  }

  @Test
  void anUnreachableAuth0IsADownstreamError() {
    auth0.close();

    assertThatThrownBy(() -> directory.search("ana", CALLER, 0, 10))
        .isInstanceOf(DownstreamServiceException.class);
  }

  @Test
  void anEmptyAnswerIsADownstreamError() {
    auth0.answerSearches(200, "");

    assertThatThrownBy(() -> directory.search("ana", CALLER, 0, 10))
        .isInstanceOf(DownstreamServiceException.class);
  }

  @Test
  void aMissingUsersListIsAnEmptyPage() {
    auth0.answerSearches(200, "{\"total\":0}");

    assertThat(directory.search("ana", CALLER, 0, 10).users()).isEmpty();
  }

  @Test
  void doesNotPagePastTheFirst1000Matches() {
    directory.search("", CALLER, 19, 50);

    assertThatThrownBy(() -> directory.search("", CALLER, 20, 50))
        .isInstanceOf(BadRequestException.class);
    assertThat(auth0.searches()).hasSize(1);
  }
}
