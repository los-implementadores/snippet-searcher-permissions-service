package org.snippetsearcher.permissions.infrastructure.auth0;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The Machine-to-Machine application that searches users in Auth0's Management API. It needs the
 * {@code read:users} scope. See the README ("Auth0") for how to create it.
 *
 * @param url the tenant, with scheme and without a trailing slash: {@code
 *     https://<tenant>.us.auth0.com}
 * @param clientId the M2M application's client id
 * @param clientSecret the M2M application's client secret
 * @param audience the Management API's identifier: {@code https://<tenant>.us.auth0.com/api/v2/}
 * @param tokenRenewalMargin how long before it expires the token is renewed
 * @param searchCacheTtl how long a search's answer is reused, and how soon an id that wasn't found
 *     is asked again
 * @param nameCacheTtl how long a user's name, looked up by id, is reused
 * @param connections the Auth0 connections of this environment's users: the search lists only them,
 *     because dev and prod share the tenant. Empty, it lists every user of the tenant
 */
@ConfigurationProperties("auth0.management")
public record Auth0Properties(
    URI url,
    String clientId,
    String clientSecret,
    String audience,
    @DefaultValue("5m") Duration tokenRenewalMargin,
    @DefaultValue("30s") Duration searchCacheTtl,
    @DefaultValue("10m") Duration nameCacheTtl,
    @DefaultValue List<String> connections) {}
