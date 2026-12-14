package org.snippetsearcher.permissions.feature.ownership.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.messaging.EventMessage;
import org.snippetsearcher.permissions.messaging.MessageDispatcher;
import org.snippetsearcher.permissions.messaging.UnprocessableMessageException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * snippet-saved and snippet-deleted as they come from snippets.out, through the dispatcher (events
 * are off in tests: the dispatcher is called with an EventMessage, as InboundStreamConsumer would).
 */
@SpringBootTest
@ActiveProfiles("test")
class OwnershipHandlersTest {

  private static final String ANA = "auth0|ana";
  private static final String BETO = "auth0|beto";

  @Autowired private MessageDispatcher dispatcher;
  @Autowired private JdbcTemplate jdbc;

  private final UUID snippetId = UUID.randomUUID();

  @Test
  void snippetSavedRegistersTheOwner() {
    dispatch("snippet-saved", saved(snippetId, ANA));

    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
  }

  @Test
  void theFieldsItDoesNotUseDoNotBreakIt() {
    dispatch(
        "snippet-saved",
        "{\"snippetId\":\""
            + snippetId
            + "\",\"ownerId\":\""
            + ANA
            + "\",\"language\":\"printscript\",\"version\":\"1.1\",\"lintRevision\":3,"
            + "\"contentKey\":{\"container\":\"snippets\",\"key\":\"k\"}}");

    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
  }

  @Test
  void aRepeatedSnippetSavedChangesNothing() {
    dispatch("snippet-saved", saved(snippetId, ANA));

    dispatch("snippet-saved", saved(snippetId, ANA));

    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
    assertThat(ownerRows(snippetId)).isOne();
  }

  @Test
  void aSnippetSavedWithAnotherOwnerDoesNotChangeIt() {
    dispatch("snippet-saved", saved(snippetId, ANA));

    dispatch("snippet-saved", saved(snippetId, BETO));

    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
  }

  @Test
  void snippetDeletedMarksTheTombstoneAndRemovesTheGrants() {
    dispatch("snippet-saved", saved(snippetId, ANA));
    jdbc.update(
        "INSERT INTO snippet_grant (snippet_id, user_id, granted_by, granted_at)"
            + " VALUES (?, ?, ?, CURRENT_TIMESTAMP)",
        snippetId,
        BETO,
        ANA);

    dispatch("snippet-deleted", saved(snippetId, ANA));

    assertThat(isDeleted(snippetId)).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM snippet_grant WHERE snippet_id = ?",
                Integer.class,
                snippetId))
        .isZero();
  }

  @Test
  void aSnippetSavedAfterTheDeleteDoesNotBringItBack() {
    dispatch("snippet-saved", saved(snippetId, ANA));
    dispatch("snippet-deleted", saved(snippetId, ANA));

    dispatch("snippet-saved", saved(snippetId, ANA));

    assertThat(isDeleted(snippetId)).isTrue();
  }

  @Test
  void anInvalidPayloadIsUnprocessableAndGoesToTheDeadLetter() {
    assertThatThrownBy(() -> dispatch("snippet-saved", "{\"snippetId\":\"" + snippetId + "\"}"))
        .isInstanceOf(UnprocessableMessageException.class)
        .hasMessageContaining("ownerId");
    assertThatThrownBy(
            () -> dispatch("snippet-deleted", "{\"snippetId\":\"not-a-uuid\",\"ownerId\":\"x\"}"))
        .isInstanceOf(UnprocessableMessageException.class);
    assertThat(ownerRows(snippetId)).isZero();
  }

  @Test
  void otherTypesFromSnippetsAreIgnored() {
    dispatch("snippet-needs-lint", saved(snippetId, ANA));

    assertThat(ownerRows(snippetId)).isZero();
  }

  private void dispatch(String type, String payload) {
    dispatcher.dispatch(new EventMessage(UUID.randomUUID().toString(), type, null, payload));
  }

  private static String saved(UUID id, String ownerId) {
    return "{\"snippetId\":\"" + id + "\",\"ownerId\":\"" + ownerId + "\"}";
  }

  private String ownerOf(UUID id) {
    return jdbc.queryForObject(
        "SELECT owner_id FROM snippet_owner WHERE snippet_id = ?", String.class, id);
  }

  private int ownerRows(UUID id) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM snippet_owner WHERE snippet_id = ?", Integer.class, id);
    return count == null ? 0 : count;
  }

  private boolean isDeleted(UUID id) {
    return jdbc.queryForObject(
        "SELECT deleted_at IS NOT NULL FROM snippet_owner WHERE snippet_id = ?", Boolean.class, id);
  }
}
