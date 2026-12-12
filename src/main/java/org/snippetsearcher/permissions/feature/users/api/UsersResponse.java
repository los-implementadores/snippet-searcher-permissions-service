package org.snippetsearcher.permissions.feature.users.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.snippetsearcher.permissions.core.users.UserPage;

/**
 * The UI's {@code PaginatedUsers}: {@code count} is every match, not only this page's.
 *
 * @param page the page, from 0
 * @param pageSize how many users per page
 * @param count every match
 * @param users the users on this page
 */
record UsersResponse(
    int page, @JsonProperty("page_size") int pageSize, long count, List<User> users) {

  static UsersResponse of(int page, int pageSize, UserPage result) {
    return new UsersResponse(
        page,
        pageSize,
        result.count(),
        result.users().stream().map(user -> new User(user.id(), user.name())).toList());
  }

  /** The UI's {@code User}. */
  record User(String id, String name) {}
}
