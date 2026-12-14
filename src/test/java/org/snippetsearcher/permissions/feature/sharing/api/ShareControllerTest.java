package org.snippetsearcher.permissions.feature.sharing.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.core.sharing.SharingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * {@code POST /shares}: every response code and the access-granted it publishes. The wait for an
 * unregistered snippet is short here ({@code sharing.owner-wait-timeout}); ReadYourWritesTest
 * covers it.
 */
@SpringBootTest(properties = "sharing.owner-wait-timeout=200ms")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ShareControllerTest {

  private static final String ANA = "auth0|ana";
  private static final String BETO = "auth0|beto";
  private static final String CARLA = "auth0|carla";

  @Autowired private MockMvc mvc;
  @Autowired private SharingService sharing;
  @Autowired private JdbcTemplate jdbc;

  private final UUID snippetId = UUID.randomUUID();

  @Test
  void theFirstShareIsCreated() throws Exception {
    sharing.registerOwner(snippetId, ANA);

    share(ANA, snippetId, BETO)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.snippetId").value(snippetId.toString()))
        .andExpect(jsonPath("$.userId").value(BETO))
        .andExpect(jsonPath("$.grantedAt").isNotEmpty());
  }

  @Test
  void sharingAgainIsOkWithTheSameBodyAndPublishesOnce() throws Exception {
    sharing.registerOwner(snippetId, ANA);
    String first = share(ANA, snippetId, BETO).andReturn().getResponse().getContentAsString();

    share(ANA, snippetId, BETO).andExpect(status().isOk()).andExpect(content().json(first, true));

    assertThat(accessGranted())
        .containsExactly("{\"snippetId\":\"" + snippetId + "\",\"userId\":\"" + BETO + "\"}");
  }

  @Test
  void sharingWithYourselfIsABadRequest() throws Exception {
    sharing.registerOwner(snippetId, ANA);

    share(ANA, snippetId, ANA)
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    assertThat(accessGranted()).isEmpty();
  }

  @Test
  void anInvalidBodyIsABadRequest() throws Exception {
    post("{\"snippetId\":\"" + snippetId + "\"}").andExpect(status().isBadRequest());
    post("{\"snippetId\":\"not-a-uuid\",\"userId\":\"" + BETO + "\"}")
        .andExpect(status().isBadRequest());
    post("{\"userId\":\"" + BETO + "\"}").andExpect(status().isBadRequest());
    post("not json").andExpect(status().isBadRequest());
  }

  @Test
  void aReaderWhoIsNotTheOwnerIsForbidden() throws Exception {
    sharing.registerOwner(snippetId, ANA);
    sharing.share(ANA, snippetId, BETO);

    share(BETO, snippetId, CARLA)
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
  }

  @Test
  void someoneWhoCannotReadItGetsNotFound() throws Exception {
    sharing.registerOwner(snippetId, ANA);

    share(BETO, snippetId, CARLA)
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
  }

  @Test
  void aDeletedSnippetIsNotFound() throws Exception {
    sharing.registerOwner(snippetId, ANA);
    sharing.deleteSnippet(snippetId, ANA);

    share(ANA, snippetId, BETO).andExpect(status().isNotFound());
  }

  @Test
  void anUnknownSnippetIsNotFoundAfterTheWait() throws Exception {
    share(ANA, snippetId, BETO).andExpect(status().isNotFound());
  }

  @Test
  void withoutATokenItIsUnauthorized() throws Exception {
    mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/shares")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(snippetId.toString(), BETO)))
        .andExpect(status().isUnauthorized());
  }

  private ResultActions share(String caller, UUID id, String userId) throws Exception {
    return mvc.perform(
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/shares")
            .with(jwt().jwt(token -> token.subject(caller)))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(id.toString(), userId)));
  }

  private ResultActions post(String json) throws Exception {
    return mvc.perform(
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/shares")
            .with(jwt().jwt(token -> token.subject(ANA)))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json));
  }

  private static String body(String id, String userId) {
    return "{\"snippetId\":\"" + id + "\",\"userId\":\"" + userId + "\"}";
  }

  private List<String> accessGranted() {
    return jdbc.queryForList(
        "SELECT payload FROM outbox_message WHERE type = 'access-granted' AND payload LIKE ?",
        String.class,
        "%" + snippetId + "%");
  }
}
