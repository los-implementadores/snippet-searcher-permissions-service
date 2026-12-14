package org.snippetsearcher.permissions.core.sharing;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The user can read the snippet and its tests.
 *
 * @param snippetId the snippet shared
 * @param userId the {@code sub} of the user it was shared with
 * @param grantedBy the {@code sub} of the owner who shared it
 * @param grantedAt when it was first shared
 */
public record Grant(UUID snippetId, String userId, String grantedBy, OffsetDateTime grantedAt) {}
