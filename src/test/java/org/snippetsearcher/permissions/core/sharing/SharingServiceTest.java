package org.snippetsearcher.permissions.core.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.core.shared.BadRequestException;
import org.snippetsearcher.permissions.core.shared.ForbiddenOperationException;
import org.snippetsearcher.permissions.core.shared.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/** Every rule of section "El dominio": who owns a snippet, who can share it and what that does. */
@SpringBootTest
@ActiveProfiles("test")
class SharingServiceTest {

  private static final String ANA = "auth0|ana";
  private static final String BETO = "auth0|beto";
  private static final String CARLA = "auth0|carla";

  @Autowired private SharingService sharing;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;

  private final UUID snippetId = UUID.randomUUID();

  // --- Owner registration

  @Test
  void theFirstSnippetSavedRegistersTheOwner() {
    assertThat(sharing.registerOwner(snippetId, ANA)).isEqualTo(OwnerRegistration.REGISTERED);

    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
  }

  @Test
  void aRepeatedSnippetSavedChangesNothing() {
    sharing.registerOwner(snippetId, ANA);

    assertThat(sharing.registerOwner(snippetId, ANA))
        .isEqualTo(OwnerRegistration.ALREADY_REGISTERED);
    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
  }

  @Test
  void theOwnerNeverChanges() {
    sharing.registerOwner(snippetId, ANA);

    assertThat(sharing.registerOwner(snippetId, BETO)).isEqualTo(OwnerRegistration.OWNER_MISMATCH);
    assertThat(ownerOf(snippetId)).isEqualTo(ANA);
  }

  // --- Sharing

  @Test
  void theOwnerSharesAndTheFirstTimeCreatesTheGrant() {
    sharing.registerOwner(snippetId, ANA);

    ShareResult result = sharing.share(ANA, snippetId, BETO);

    assertThat(result.created()).isTrue();
    assertThat(result.grant().snippetId()).isEqualTo(snippetId);
    assertThat(result.grant().userId()).isEqualTo(BETO);
    assertThat(result.grant().grantedBy()).isEqualTo(ANA);
    assertThat(result.grant().grantedAt()).isNotNull();
  }

  @Test
  void sharingAgainReturnsTheSameGrantAndPublishesNothingNew() {
    sharing.registerOwner(snippetId, ANA);
    ShareResult first = sharing.share(ANA, snippetId, BETO);

    ShareResult second = sharing.share(ANA, snippetId, BETO);

    assertThat(second.created()).isFalse();
    assertThat(second.grant()).isEqualTo(first.grant());
    assertThat(grantCount(snippetId)).isOne();
    assertThat(accessGrantedPayloads()).hasSize(1);
  }

  @Test
  void accessGrantedCarriesExactlySnippetIdAndUserId() {
    sharing.registerOwner(snippetId, ANA);

    sharing.share(ANA, snippetId, BETO);

    assertThat(accessGrantedPayloads())
        .containsExactly("{\"snippetId\":\"" + snippetId + "\",\"userId\":\"" + BETO + "\"}");
  }

  @Test
  void nothingIsPublishedIfTheTransactionRollsBack() {
    sharing.registerOwner(snippetId, ANA);

    transaction.executeWithoutResult(
        status -> {
          sharing.share(ANA, snippetId, BETO);
          status.setRollbackOnly();
        });

    assertThat(grantCount(snippetId)).isZero();
    assertThat(accessGrantedPayloads()).isEmpty();
  }

  @Test
  void sharingWithYourselfIsABadRequest() {
    sharing.registerOwner(snippetId, ANA);

    assertThatThrownBy(() -> sharing.share(ANA, snippetId, ANA))
        .isInstanceOf(BadRequestException.class);
    assertThat(grantCount(snippetId)).isZero();
  }

  @Test
  void someoneWhoCanReadButDoesNotOwnGetsForbidden() {
    sharing.registerOwner(snippetId, ANA);
    sharing.share(ANA, snippetId, BETO);

    assertThatThrownBy(() -> sharing.share(BETO, snippetId, CARLA))
        .isInstanceOf(ForbiddenOperationException.class);
    assertThat(grantCount(snippetId)).isOne();
  }

  @Test
  void someoneWhoCannotReadGetsNotFound() {
    sharing.registerOwner(snippetId, ANA);

    assertThatThrownBy(() -> sharing.share(BETO, snippetId, CARLA))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThat(grantCount(snippetId)).isZero();
  }

  @Test
  void anUnknownSnippetIsNotFound() {
    assertThatThrownBy(() -> sharing.share(ANA, snippetId, BETO))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void theTargetUserIsNotCheckedAgainstTheDirectory() {
    sharing.registerOwner(snippetId, ANA);

    assertThat(sharing.share(ANA, snippetId, "auth0|nobody-has-this-id").created()).isTrue();
  }

  // --- Deletion and tombstone

  @Test
  void deletingMarksTheTombstoneAndRemovesTheGrants() {
    sharing.registerOwner(snippetId, ANA);
    sharing.share(ANA, snippetId, BETO);

    sharing.deleteSnippet(snippetId, ANA);

    assertThat(grantCount(snippetId)).isZero();
    assertThat(isDeleted(snippetId)).isTrue();
    assertThatThrownBy(() -> sharing.share(ANA, snippetId, CARLA))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void aLateSnippetSavedDoesNotBringADeletedSnippetBack() {
    sharing.registerOwner(snippetId, ANA);
    sharing.deleteSnippet(snippetId, ANA);

    assertThat(sharing.registerOwner(snippetId, ANA)).isEqualTo(OwnerRegistration.DELETED);
    assertThat(isDeleted(snippetId)).isTrue();
    assertThatThrownBy(() -> sharing.share(ANA, snippetId, BETO))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void aDeleteThatArrivesBeforeItsSnippetSavedLeavesTheTombstone() {
    sharing.deleteSnippet(snippetId, ANA);

    assertThat(sharing.registerOwner(snippetId, ANA)).isEqualTo(OwnerRegistration.DELETED);
    assertThat(isDeleted(snippetId)).isTrue();
  }

  @Test
  void deletingTwiceIsHarmless() {
    sharing.registerOwner(snippetId, ANA);
    sharing.deleteSnippet(snippetId, ANA);

    sharing.deleteSnippet(snippetId, ANA);

    assertThat(isDeleted(snippetId)).isTrue();
  }

  @Test
  void aSnippetIsKnownOnceRegisteredOrDeleted() {
    UUID deleted = UUID.randomUUID();
    sharing.registerOwner(snippetId, ANA);
    sharing.deleteSnippet(deleted, ANA);

    assertThat(sharing.isKnown(snippetId)).isTrue();
    assertThat(sharing.isKnown(deleted)).isTrue();
    assertThat(sharing.isKnown(UUID.randomUUID())).isFalse();
  }

  private String ownerOf(UUID id) {
    return jdbc.queryForObject(
        "SELECT owner_id FROM snippet_owner WHERE snippet_id = ?", String.class, id);
  }

  private boolean isDeleted(UUID id) {
    return jdbc.queryForObject(
        "SELECT deleted_at IS NOT NULL FROM snippet_owner WHERE snippet_id = ?", Boolean.class, id);
  }

  private int grantCount(UUID id) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM snippet_grant WHERE snippet_id = ?", Integer.class, id);
    return count == null ? 0 : count;
  }

  private List<String> accessGrantedPayloads() {
    return jdbc.queryForList(
        "SELECT payload FROM outbox_message WHERE type = 'access-granted' AND payload LIKE ?",
        String.class,
        "%" + snippetId + "%");
  }
}
