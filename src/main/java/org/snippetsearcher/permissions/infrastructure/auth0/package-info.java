/**
 * Auth0's Management API, behind {@link org.snippetsearcher.permissions.core.users.UserDirectory}.
 * It calls Auth0 with this service's own Machine-to-Machine credentials (client credentials), never
 * with the user's token, which doesn't leave the platform. The token and the searches are cached:
 * the Management API's rate limits are per tenant.
 */
package org.snippetsearcher.permissions.infrastructure.auth0;
