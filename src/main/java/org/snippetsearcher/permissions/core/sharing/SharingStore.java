package org.snippetsearcher.permissions.core.sharing;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The {@code snippet_owner} and {@code snippet_grant} tables. Package-private: only {@link
 * SharingService} uses it, and it is where the rules live. Inserts use {@code ON CONFLICT DO
 * NOTHING}, so two replicas doing the same at once insert once and both learn whether they did.
 */
@Repository
class SharingStore {

  private final JdbcTemplate jdbc;

  SharingStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** The owner row, locked until the transaction ends when {@code lock} is true. */
  Optional<Owner> findOwner(UUID snippetId, boolean lock) {
    return jdbc
        .query(
            "SELECT owner_id, deleted_at FROM snippet_owner WHERE snippet_id = ?"
                + (lock ? " FOR UPDATE" : ""),
            (row, index) ->
                new Owner(row.getString("owner_id"), row.getObject("deleted_at") != null),
            snippetId)
        .stream()
        .findFirst();
  }

  /** Whether the snippet has an owner row, deleted or not. Short and outside any transaction. */
  boolean isKnown(UUID snippetId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM snippet_owner WHERE snippet_id = ?", Integer.class, snippetId);
    return count != null && count > 0;
  }

  boolean insertOwner(UUID snippetId, String ownerId, OffsetDateTime now) {
    return jdbc.update(
            "INSERT INTO snippet_owner (snippet_id, owner_id, registered_at) VALUES (?, ?, ?)"
                + " ON CONFLICT DO NOTHING",
            snippetId,
            ownerId,
            now)
        > 0;
  }

  /**
   * Marks the snippet as deleted. A delete that arrives before its snippet-saved leaves the
   * tombstone right away, with the owner of the event.
   */
  void tombstone(UUID snippetId, String ownerId, OffsetDateTime now) {
    int inserted =
        jdbc.update(
            "INSERT INTO snippet_owner (snippet_id, owner_id, registered_at, deleted_at)"
                + " VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
            snippetId,
            ownerId,
            now,
            now);
    if (inserted == 0) {
      jdbc.update(
          "UPDATE snippet_owner SET deleted_at = ? WHERE snippet_id = ? AND deleted_at IS NULL",
          now,
          snippetId);
    }
  }

  boolean hasGrant(UUID snippetId, String userId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM snippet_grant WHERE snippet_id = ? AND user_id = ?",
            Integer.class,
            snippetId,
            userId);
    return count != null && count > 0;
  }

  boolean insertGrant(UUID snippetId, String userId, String grantedBy, OffsetDateTime now) {
    return jdbc.update(
            "INSERT INTO snippet_grant (snippet_id, user_id, granted_by, granted_at)"
                + " VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
            snippetId,
            userId,
            grantedBy,
            now)
        > 0;
  }

  Grant findGrant(UUID snippetId, String userId) {
    return jdbc.queryForObject(
        "SELECT granted_by, granted_at FROM snippet_grant WHERE snippet_id = ? AND user_id = ?",
        (row, index) ->
            new Grant(
                snippetId,
                userId,
                row.getString("granted_by"),
                row.getObject("granted_at", OffsetDateTime.class)),
        snippetId,
        userId);
  }

  int deleteGrants(UUID snippetId) {
    return jdbc.update("DELETE FROM snippet_grant WHERE snippet_id = ?", snippetId);
  }

  record Owner(String ownerId, boolean deleted) {}
}
