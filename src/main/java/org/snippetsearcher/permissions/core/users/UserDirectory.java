package org.snippetsearcher.permissions.core.users;

import java.util.List;
import java.util.Set;

/**
 * Searches the platform's users. The implementation talks to the identity provider (Auth0's
 * Management API); a failure there is a {@link
 * org.snippetsearcher.permissions.core.shared.DownstreamServiceException}.
 */
public interface UserDirectory {

  /**
   * One page of the users whose name starts with {@code name}, leaving out {@code excludedUserId}.
   *
   * @param name what the user typed; empty means every user
   * @param excludedUserId the caller, who is never in the results
   * @param page the page, from 0
   * @param pageSize how many users per page
   */
  UserPage search(String name, String excludedUserId, int page, int pageSize);

  /**
   * The users with these ids, the caller included: the names to show instead of a {@code sub}. An
   * id that is not a user (or that the identity provider can't find yet) is left out.
   *
   * @param ids the users' {@code sub}s
   */
  List<DirectoryUser> findByIds(Set<String> ids);
}
