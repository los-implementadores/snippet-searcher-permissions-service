package org.snippetsearcher.permissions.infrastructure.auth0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.FakeManagementApi;
import org.snippetsearcher.permissions.core.shared.DownstreamServiceException;
import org.snippetsearcher.permissions.core.users.DirectoryUser;
import org.springframework.web.client.RestClient;

/**
 * The lookup by id against a fake Management API: the names to show for the snippets' authors, one
 * search for the ids it doesn't have, and how long it keeps a name or a miss.
 */
class Auth0UserLookupTest {

  private final FakeManagementApi auth0 = new FakeManagementApi();
  private final MutableClock clock = new MutableClock();
  private Auth0UserDirectory directory;

  @BeforeEach
  void setUp() {
    Auth0Properties properties =
        new Auth0Properties(
            auth0.url(),
            "client-id",
            "client-secret",
            "https://tenant.test/api/v2/",
            Duration.ofMinutes(5),
            Duration.ofSeconds(30),
            Duration.ofMinutes(10),
            List.of());
    RestClient client = RestClient.builder().baseUrl(auth0.url().toString()).build();
    directory =
        new Auth0UserDirectory(
            client, new ManagementTokens(client, properties, clock), properties, clock);
  }

  @AfterEach
  void tearDown() {
    auth0.close();
  }

  @Test
  void looksUpExactlyTheIdsAskedForWithOnlyIdAndName() {
    directory.findByIds(new LinkedHashSet<>(List.of("auth0|ana", "google-oauth2|beto")));

    assertThat(auth0.searches())
        .singleElement()
        .isEqualTo(
            Map.of(
                "q", "user_id:\"auth0|ana\" OR user_id:\"google-oauth2|beto\"",
                "search_engine", "v3",
                "include_totals", "true",
                "fields", "user_id,name",
                "include_fields", "true",
                "page", "0",
                "per_page", "2"));
  }

  @Test
  void aLookupLeavesOutTheIdsAuth0DoesNotKnow() {
    auth0.answerSearches(
        200,
        """
        {"total":1,"users":[{"user_id":"auth0|ana","name":"ana@example.com"}]}
        """);

    assertThat(directory.findByIds(Set.of("auth0|ana", "auth0|gone")))
        .containsExactly(new DirectoryUser("auth0|ana", "ana@example.com"));
  }

  @Test
  void reusesANameFor10MinutesAndAsksOnlyForTheMissingIds() {
    auth0.answerSearches(
        200, "{\"total\":1,\"users\":[{\"user_id\":\"auth0|ana\",\"name\":\"Ana\"}]}");
    directory.findByIds(Set.of("auth0|ana"));

    clock.advance(Duration.ofMinutes(9));
    auth0.answerSearches(
        200, "{\"total\":1,\"users\":[{\"user_id\":\"auth0|beto\",\"name\":\"Beto\"}]}");
    assertThat(directory.findByIds(new LinkedHashSet<>(List.of("auth0|ana", "auth0|beto"))))
        .containsExactlyInAnyOrder(
            new DirectoryUser("auth0|ana", "Ana"), new DirectoryUser("auth0|beto", "Beto"));
    assertThat(auth0.searches()).hasSize(2);
    assertThat(auth0.searches().get(1)).containsEntry("q", "user_id:\"auth0|beto\"");

    clock.advance(Duration.ofMinutes(1));
    directory.findByIds(Set.of("auth0|ana"));
    assertThat(auth0.searches()).hasSize(3);
  }

  @Test
  void asksAgainAfter30SecondsForAnIdItDidNotFind() {
    directory.findByIds(Set.of("auth0|new"));
    clock.advance(Duration.ofSeconds(29));
    assertThat(directory.findByIds(Set.of("auth0|new"))).isEmpty();
    assertThat(auth0.searches()).hasSize(1);

    clock.advance(Duration.ofSeconds(1));
    auth0.answerSearches(
        200, "{\"total\":1,\"users\":[{\"user_id\":\"auth0|new\",\"name\":\"New\"}]}");
    assertThat(directory.findByIds(Set.of("auth0|new")))
        .containsExactly(new DirectoryUser("auth0|new", "New"));
  }

  @Test
  void aFailedLookupIsADownstreamErrorAndIsNotCached() {
    auth0.answerSearches(429, "{\"statusCode\":429}");
    assertThatThrownBy(() -> directory.findByIds(Set.of("auth0|ana")))
        .isInstanceOf(DownstreamServiceException.class)
        .hasMessageContaining("429");

    auth0.answerSearches(
        200, "{\"total\":1,\"users\":[{\"user_id\":\"auth0|ana\",\"name\":\"Ana\"}]}");
    assertThat(directory.findByIds(Set.of("auth0|ana")))
        .containsExactly(new DirectoryUser("auth0|ana", "Ana"));
  }
}
