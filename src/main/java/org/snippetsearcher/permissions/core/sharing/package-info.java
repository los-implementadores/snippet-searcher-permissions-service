/**
 * Who can read each snippet: its owner (learned from the snippets service's events) and the users
 * it was shared with. {@link org.snippetsearcher.permissions.core.sharing.SharingService} holds the
 * rules and is the only one that touches the {@code snippet_owner} and {@code snippet_grant}
 * tables.
 */
package org.snippetsearcher.permissions.core.sharing;
