package org.snippetsearcher.permissions.feature.users.api;

import java.util.List;
import org.snippetsearcher.permissions.core.users.DirectoryUser;

/**
 * The users asked for by id, with the UI's {@code User} shape. An id that is not a user is left
 * out.
 *
 * @param users the users found, in no particular order
 */
record UserLookupResponse(List<UsersResponse.User> users) {

  static UserLookupResponse of(List<DirectoryUser> users) {
    return new UserLookupResponse(
        users.stream().map(user -> new UsersResponse.User(user.id(), user.name())).toList());
  }
}
