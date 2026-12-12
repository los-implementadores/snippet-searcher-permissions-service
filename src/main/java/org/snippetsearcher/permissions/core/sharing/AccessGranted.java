package org.snippetsearcher.permissions.core.sharing;

import java.util.UUID;

/**
 * Published to {@code permissions.out} when a grant is created. The snippets service keeps its own
 * copy of who can read each snippet from it, so the keys are a contract: {@code {snippetId,
 * userId}}, exactly.
 */
record AccessGranted(UUID snippetId, String userId) {

  static final String TYPE = "access-granted";
}
