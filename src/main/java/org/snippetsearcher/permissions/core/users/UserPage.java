package org.snippetsearcher.permissions.core.users;

import java.util.List;

/**
 * One page of a user search.
 *
 * @param count every match, not only the ones on this page
 * @param users the users on this page
 */
public record UserPage(long count, List<DirectoryUser> users) {

  public UserPage {
    users = List.copyOf(users);
  }
}
