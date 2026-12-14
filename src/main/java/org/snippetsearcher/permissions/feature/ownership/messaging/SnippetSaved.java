package org.snippetsearcher.permissions.feature.ownership.messaging;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * {@code snippet-saved} from {@code snippets.out}. It carries more fields (language, version,
 * content keys, revisions) that this service doesn't use: only the ones it needs are declared, so
 * an extra field never breaks it and a missing one sends the message to the dead letter stream.
 */
record SnippetSaved(@NotNull UUID snippetId, @NotBlank String ownerId) {

  static final String TYPE = "snippet-saved";
}
