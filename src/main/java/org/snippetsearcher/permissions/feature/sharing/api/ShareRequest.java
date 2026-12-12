package org.snippetsearcher.permissions.feature.sharing.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * {@code POST /shares}: share the snippet with the user, for reading.
 *
 * @param snippetId the snippet, as the snippets service names it
 * @param userId the {@code sub} of the user, as {@code GET /users} returns it
 */
record ShareRequest(@NotNull UUID snippetId, @NotBlank @Size(max = 255) String userId) {}
