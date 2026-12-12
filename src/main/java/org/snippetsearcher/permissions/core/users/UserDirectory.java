package org.snippetsearcher.permissions.core.users;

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
}
