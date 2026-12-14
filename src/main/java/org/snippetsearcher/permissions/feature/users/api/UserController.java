package org.snippetsearcher.permissions.feature.users.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.snippetsearcher.permissions.core.users.UserDirectory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Searching users to share a snippet with (US 7: the list filters while the user types). Behind the
 * proxy it is {@code GET /api/permissions/users}.
 *
 * <ul>
 *   <li>{@code name}: prefix of the user's name, case-insensitive; empty means every user.
 *   <li>{@code page} from 0 and {@code page_size} from 1 to 50 (10 by default). Anything else is a
 *       400.
 *   <li>The caller is never in the results. Only {@code id} and {@code name} come back.
 *   <li>502 if Auth0 fails or rate-limits the search.
 * </ul>
 */
@RestController
class UserController {

  static final int MAX_PAGE_SIZE = 50;

  private final UserDirectory directory;

  UserController(UserDirectory directory) {
    this.directory = directory;
  }

  @GetMapping("/users")
  UsersResponse search(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(defaultValue = "") @Size(max = 100) String name,
      @RequestParam(defaultValue = "0") @Min(0) int page,
      @RequestParam(name = "page_size", defaultValue = "10") @Min(1) @Max(MAX_PAGE_SIZE)
          int pageSize) {
    return UsersResponse.of(
        page, pageSize, directory.search(name.strip(), jwt.getSubject(), page, pageSize));
  }
}
