package org.snippetsearcher.permissions.infrastructure.auth0;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The {@code q} of a user search, in the Lucene syntax of Auth0's search engine v3. What the user
 * typed goes inside a query language, so its special characters are escaped: {@code a:b} looks for
 * names starting with "a:b", not in another field.
 *
 * <ul>
 *   <li>Prefix search ({@code name:ana*}): a leading wildcard needs at least 3 characters, and the
 *       list filters from the first one. {@code name} is case-insensitive in Auth0 (it is a
 *       normalized field).
 *   <li>{@code NOT user_id:"<caller>"} takes the caller out in Auth0 itself, so {@code total} and
 *       the pages stay right.
 *   <li>{@code identities.connection:"<connection>"} keeps only the environment's users: dev and
 *       prod share the tenant, each with its own connections. No connections, no filter.
 * </ul>
 */
final class SearchQuery {

  /**
   * Lucene's special characters, plus the ones Elasticsearch (behind Auth0's search) reserves. A
   * space is escaped too, so "ana p" stays one prefix.
   */
  private static final Set<Character> SPECIAL =
      Set.of(
          '+', '-', '=', '&', '|', '!', '(', ')', '{', '}', '[', ']', '^', '"', '~', '*', '?', ':',
          '\\', '/', ' ');

  /** Can't be escaped in Elasticsearch's query string: dropped. */
  private static final Set<Character> UNESCAPABLE = Set.of('<', '>');

  private SearchQuery() {}

  static String of(String name, String excludedUserId, Collection<String> connections) {
    String exclusion = "NOT user_id:\"" + quoted(excludedUserId) + "\"";
    String prefix = escaped(name);
    String query = prefix.isEmpty() ? exclusion : "name:" + prefix + "* AND " + exclusion;
    if (connections.isEmpty()) {
      return query;
    }
    return query
        + " AND ("
        + connections.stream()
            .map(connection -> "identities.connection:\"" + quoted(connection) + "\"")
            .collect(Collectors.joining(" OR "))
        + ")";
  }

  /** Exactly these users: {@code user_id:"<a>" OR user_id:"<b>"}. */
  static String ofIds(Collection<String> ids) {
    return ids.stream()
        .map(id -> "user_id:\"" + quoted(id) + "\"")
        .collect(Collectors.joining(" OR "));
  }

  /** Escapes every special character with a backslash; whitespace counts as a space. */
  static String escaped(String text) {
    StringBuilder escaped = new StringBuilder(text.length() * 2);
    for (char c : text.toCharArray()) {
      char normalized = Character.isWhitespace(c) ? ' ' : c;
      if (UNESCAPABLE.contains(normalized)) {
        continue;
      }
      if (SPECIAL.contains(normalized)) {
        escaped.append('\\');
      }
      escaped.append(normalized);
    }
    return escaped.toString();
  }

  /** Inside double quotes only {@code "} and {@code \} are special. */
  private static String quoted(String text) {
    return text.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
