package org.snippetsearcher.permissions.infrastructure.auth0;

import java.time.Clock;
import org.snippetsearcher.permissions.core.users.UserDirectory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Wires the Auth0 adapter. Its {@link RestClient} comes from a plain {@code RestClient.Builder}
 * (with the timeouts of {@code spring.http.clients}), not from {@code ServiceClientFactory}: that
 * one forwards the user's token, which must not reach a third party.
 */
@Configuration
class Auth0Config {

  @Bean
  UserDirectory userDirectory(RestClient.Builder builder, Auth0Properties properties) {
    RestClient client = builder.clone().baseUrl(properties.url().toString()).build();
    Clock clock = Clock.systemUTC();
    return new Auth0UserDirectory(
        client, new ManagementTokens(client, properties, clock), properties, clock);
  }
}
