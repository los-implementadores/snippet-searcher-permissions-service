package org.snippetsearcher.permissions.feature.users.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashSet;
import java.util.List;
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
 *
 * <p>{@code GET /api/permissions/users/lookup?id=<sub>&id=<sub>} gives the names of those users,
 * the caller included: the UI shows them as the snippets' authors instead of a {@code sub}. From 1
 * to 50 ids; the unknown ones are left out. It shows nothing the search doesn't.
 */
@RestController
class UserController {

  static final int MAX_PAGE_SIZE = 50;
  static final int MAX_LOOKUP_IDS = 50;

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

  @GetMapping("/users/lookup")
  UserLookupResponse lookup(
      @RequestParam("id") @Size(min = 1, max = MAX_LOOKUP_IDS)
          List<@NotBlank @Size(max = 256) String> ids) {
    return UserLookupResponse.of(directory.findByIds(new LinkedHashSet<>(ids)));
  }
}
