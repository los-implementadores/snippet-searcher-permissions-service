package org.snippetsearcher.permissions.core.sharing;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.snippetsearcher.permissions.core.shared.BadRequestException;
import org.snippetsearcher.permissions.core.shared.ForbiddenOperationException;
import org.snippetsearcher.permissions.core.shared.ResourceNotFoundException;
import org.snippetsearcher.permissions.core.sharing.SharingStore.Owner;
import org.snippetsearcher.permissions.messaging.EventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules of who can read each snippet. This service is the source of that information; the
 * snippets service keeps a projection of it, fed by {@code access-granted}.
 *
 * <ul>
 *   <li>The owner of a snippet is registered by its first {@code snippet-saved} and never changes.
 *   <li>A deleted snippet keeps its row as a tombstone, so a late {@code snippet-saved} can't bring
 *       it back, and loses its grants.
 *   <li>Only the owner shares. Someone who can read the snippet but doesn't own it gets 403;
 *       someone who can't read it, or a snippet that doesn't exist or was deleted, gets 404, so its
 *       existence is not revealed.
 *   <li>Sharing with oneself is a 400.
 *   <li>Sharing is idempotent: the second time returns the same grant and publishes nothing. {@code
 *       access-granted} goes out only when the row was inserted, in the same transaction, through
 *       the outbox.
 *   <li>The target user is not checked against Auth0: the UI picks it from the search, and a grant
 *       to an id nobody has gives access to nobody.
 * </ul>
 */
@Service
public class SharingService {

  private static final Logger LOGGER = LoggerFactory.getLogger(SharingService.class);

  private final SharingStore store;
  private final EventPublisher events;
  private final Clock clock = Clock.systemUTC();

  public SharingService(SharingStore store, EventPublisher events) {
    this.store = store;
    this.events = events;
  }

  /**
   * Registers the owner of a snippet, if it is new. A snippet already registered keeps its owner:
   * one that comes with another owner is logged as an error and not changed.
   */
  @Transactional
  public OwnerRegistration registerOwner(UUID snippetId, String ownerId) {
    if (store.insertOwner(snippetId, ownerId, now())) {
      LOGGER.info("owner registered, snippetId={}", snippetId);
      return OwnerRegistration.REGISTERED;
    }
    Owner owner = store.findOwner(snippetId, false).orElseThrow();
    if (owner.deleted()) {
      LOGGER.info("snippet-saved for a deleted snippet ignored, snippetId={}", snippetId);
      return OwnerRegistration.DELETED;
    }
    if (!owner.ownerId().equals(ownerId)) {
      LOGGER.error(
          "snippet-saved with another owner ignored, the owner doesn't change, snippetId={}",
          snippetId);
      return OwnerRegistration.OWNER_MISMATCH;
    }
    return OwnerRegistration.ALREADY_REGISTERED;
  }

  /** Marks the snippet as deleted (tombstone) and removes its grants. Repeating it is harmless. */
  @Transactional
  public void deleteSnippet(UUID snippetId, String ownerId) {
    // Locks the row first, so a share running at the same time can't add a grant after this.
    store.findOwner(snippetId, true);
    store.tombstone(snippetId, ownerId, now());
    int grants = store.deleteGrants(snippetId);
    LOGGER.info("snippet deleted, snippetId={}, grantsRemoved={}", snippetId, grants);
  }

  /**
   * Whether the snippet is known here, as owned or deleted. A short query outside any transaction:
   * the read-your-writes wait asks it repeatedly without holding a connection.
   */
  public boolean isKnown(UUID snippetId) {
    return store.isKnown(snippetId);
  }

  /**
   * Shares the snippet for reading with another user.
   *
   * @param callerId the {@code sub} of who shares
   * @throws BadRequestException if the caller shares with themselves
   * @throws ResourceNotFoundException if the snippet doesn't exist, was deleted or the caller can't
   *     read it
   * @throws ForbiddenOperationException if the caller can read the snippet but doesn't own it
   */
  @Transactional
  public ShareResult share(String callerId, UUID snippetId, String userId) {
    if (callerId.equals(userId)) {
      throw new BadRequestException("A snippet cannot be shared with yourself");
    }
    Optional<Owner> owner = store.findOwner(snippetId, true).filter(found -> !found.deleted());
    if (owner.isEmpty()) {
      throw notFound(snippetId);
    }
    if (!owner.get().ownerId().equals(callerId)) {
      if (store.hasGrant(snippetId, callerId)) {
        throw new ForbiddenOperationException("Only the owner of a snippet can share it");
      }
      throw notFound(snippetId);
    }
    boolean created = store.insertGrant(snippetId, userId, callerId, now());
    if (created) {
      events.publish(AccessGranted.TYPE, new AccessGranted(snippetId, userId));
      // The caller is already in the line (MDC userId); sharedWith is the other user's sub.
      LOGGER.info("share granted, snippetId={}, sharedWith={}", snippetId, userId);
    } else {
      LOGGER.info("share already granted, snippetId={}, sharedWith={}", snippetId, userId);
    }
    return new ShareResult(store.findGrant(snippetId, userId), created);
  }

  private static ResourceNotFoundException notFound(UUID snippetId) {
    return new ResourceNotFoundException("Snippet " + snippetId + " not found");
  }

  /** Microseconds, which is what Postgres keeps: what is returned is what is stored. */
  private OffsetDateTime now() {
    return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }
}
