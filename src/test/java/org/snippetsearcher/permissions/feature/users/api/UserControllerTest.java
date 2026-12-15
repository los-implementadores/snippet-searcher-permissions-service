package org.snippetsearcher.permissions.feature.users.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.FakeManagementApi;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * {@code GET /users} end to end, against a fake of Auth0's Management API: the UI's {@code
 * PaginatedUsers} shape, the paging rules and the 502 when Auth0 fails.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserControllerTest {

  private static final String CALLER = "auth0|caller";
  private static final FakeManagementApi AUTH0 = new FakeManagementApi();

  @Autowired private MockMvc mvc;

  // Each test searches something different: the 30 s cache would otherwise answer.
  private static int searches;

  @DynamicPropertySource
  static void auth0(DynamicPropertyRegistry registry) {
    registry.add("auth0.management.url", () -> AUTH0.url().toString());
  }

  @AfterAll
  static void stopAuth0() {
    AUTH0.close();
  }

  @BeforeEach
  void resetAuth0() {
    AUTH0.reset();
    searches++;
  }

  @Test
  void answersTheUisPaginatedUsers() throws Exception {
    AUTH0.answerSearches(
        200,
        """
        {"start":5,"limit":5,"length":1,"total":6,"users":[
          {"user_id":"auth0|ana","name":"Ana Pérez"}]}
        """);

    mvc.perform(search("?name=ana" + searches + "&page=1&page_size=5"))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"page":1,"page_size":5,"count":6,
                     "users":[{"id":"auth0|ana","name":"Ana Pérez"}]}
                    """,
                    true));
  }

  @Test
  void leavesTheCallerOutAndUsesThePrefix() throws Exception {
    mvc.perform(search("").param("name", "  be" + searches + "  ")).andExpect(status().isOk());

    assertThat(AUTH0.searches().getFirst().get("q"))
        .isEqualTo("name:be" + searches + "* AND NOT user_id:\"" + CALLER + "\"");
  }

  @Test
  void withoutParametersItIsTheFirstPageOfTenOfEveryone() throws Exception {
    mvc.perform(get("/users").with(jwt().jwt(token -> token.subject("auth0|someone-" + searches))))
        .andExpect(status().isOk())
        .andExpect(content().json("{\"page\":0,\"page_size\":10,\"count\":0,\"users\":[]}", true));

    assertThat(AUTH0.searches().getFirst())
        .containsEntry("q", "NOT user_id:\"auth0|someone-" + searches + "\"")
        .containsEntry("page", "0")
        .containsEntry("per_page", "10");
  }

  @Test
  void invalidPagingIsABadRequest() throws Exception {
    for (String query :
        new String[] {
          "?page=-1", "?page_size=0", "?page_size=51", "?page=x", "?name=" + "a".repeat(101)
        }) {
      mvc.perform(search(query))
          .andExpect(status().isBadRequest())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }
    mvc.perform(search("?page=20&page_size=50")).andExpect(status().isBadRequest());
    assertThat(AUTH0.searches()).isEmpty();
  }

  @Test
  void aRateLimitedAuth0IsABadGateway() throws Exception {
    AUTH0.answerSearches(429, "{\"statusCode\":429,\"error\":\"Too Many Requests\"}");

    mvc.perform(search("?name=rate" + searches))
        .andExpect(status().isBadGateway())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
  }

  @Test
  void aFailingAuth0IsABadGateway() throws Exception {
    AUTH0.answerSearches(500, "{}");

    mvc.perform(search("?name=down" + searches)).andExpect(status().isBadGateway());
  }

  @Test
  void needsAToken() throws Exception {
    mvc.perform(get("/users")).andExpect(status().isUnauthorized());
    assertThat(AUTH0.searches()).isEmpty();
  }

  private static MockHttpServletRequestBuilder search(String query) {
    return get("/users" + query).with(jwt().jwt(token -> token.subject(CALLER)));
  }

  @Test
  void looksUpNamesByIdTheCallerIncluded() throws Exception {
    String ana = "auth0|ana-" + searches;
    AUTH0.answerSearches(
        200,
        """
        {"total":2,"users":[
          {"user_id":"%s","name":"Me"},
          {"user_id":"%s","name":"ana@example.com"}]}
        """
            .formatted(CALLER + searches, ana));

    mvc.perform(lookup(CALLER + searches, ana, ana))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"users":[{"id":"%s","name":"Me"},{"id":"%s","name":"ana@example.com"}]}
                    """
                        .formatted(CALLER + searches, ana),
                    true));
    assertThat(AUTH0.searches().getFirst())
        .containsEntry("q", "user_id:\"" + CALLER + searches + "\" OR user_id:\"" + ana + "\"")
        .containsEntry("per_page", "2");
  }

  @Test
  void aLookupNeedsFrom1To50Ids() throws Exception {
    mvc.perform(get("/users/lookup").with(jwt().jwt(token -> token.subject(CALLER))))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    String[] tooMany = new String[UserController.MAX_LOOKUP_IDS + 1];
    for (int i = 0; i < tooMany.length; i++) {
      tooMany[i] = "auth0|user-" + i;
    }
    mvc.perform(lookup(tooMany)).andExpect(status().isBadRequest());
    mvc.perform(lookup(" ")).andExpect(status().isBadRequest());
    assertThat(AUTH0.searches()).isEmpty();
  }

  @Test
  void aFailingAuth0LookupIsABadGateway() throws Exception {
    AUTH0.answerSearches(503, "{}");
    mvc.perform(lookup("auth0|down-" + searches))
        .andExpect(status().isBadGateway())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
  }

  @Test
  void aLookupNeedsAToken() throws Exception {
    mvc.perform(get("/users/lookup").param("id", "auth0|ana")).andExpect(status().isUnauthorized());
    assertThat(AUTH0.searches()).isEmpty();
  }

  private static MockHttpServletRequestBuilder lookup(String... ids) {
    return get("/users/lookup").param("id", ids).with(jwt().jwt(token -> token.subject(CALLER)));
  }
}
