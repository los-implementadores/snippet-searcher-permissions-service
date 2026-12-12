package org.snippetsearcher.permissions.feature.ownership.messaging;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** {@code snippet-deleted} from {@code snippets.out}: {@code {snippetId, ownerId}}. */
record SnippetDeleted(@NotNull UUID snippetId, @NotBlank String ownerId) {

  static final String TYPE = "snippet-deleted";
}
