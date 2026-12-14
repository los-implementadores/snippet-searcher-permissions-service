package org.snippetsearcher.permissions.feature.sharing.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.snippetsearcher.permissions.core.sharing.Grant;

/** The grant: the same body the first time (201) and the next ones (200). */
record ShareResponse(UUID snippetId, String userId, OffsetDateTime grantedAt) {

  static ShareResponse of(Grant grant) {
    return new ShareResponse(grant.snippetId(), grant.userId(), grant.grantedAt());
  }
}
