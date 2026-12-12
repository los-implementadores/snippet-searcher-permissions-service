package org.snippetsearcher.permissions.feature.sharing.api;

import jakarta.validation.Valid;
import org.snippetsearcher.permissions.core.sharing.ShareResult;
import org.snippetsearcher.permissions.feature.sharing.ShareRequests;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sharing a snippet (US 7). Behind the proxy it is {@code POST /api/permissions/shares}.
 *
 * <ul>
 *   <li>201 with the grant the first time, 200 with the same body the next ones.
 *   <li>400 if the body is invalid or the caller shares with themselves; 403 if the caller can read
 *       the snippet but doesn't own it; 404 if they can't read it, or it doesn't exist or was
 *       deleted.
 *   <li>A snippet not registered yet waits for its owner first (read-your-writes, up to {@code
 *       sharing.owner-wait-timeout}) and is a 404 if it doesn't show up.
 * </ul>
 *
 * <p>The UI expects the snippet back from {@code shareSnippet}: its adapter asks the snippets
 * service for it after the 201. This service doesn't know the snippet's data.
 */
@RestController
class ShareController {

  private final ShareRequests shares;

  ShareController(ShareRequests shares) {
    this.shares = shares;
  }

  @PostMapping("/shares")
  ResponseEntity<ShareResponse> share(
      @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ShareRequest request) {
    ShareResult result = shares.share(jwt.getSubject(), request.snippetId(), request.userId());
    return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(ShareResponse.of(result.grant()));
  }
}
