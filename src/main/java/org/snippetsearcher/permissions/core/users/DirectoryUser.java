package org.snippetsearcher.permissions.core.users;

/**
 * A user as the search shows it: only what it takes to pick them.
 *
 * @param id the user's {@code sub}, the same id in every service
 * @param name their display name
 */
public record DirectoryUser(String id, String name) {}
