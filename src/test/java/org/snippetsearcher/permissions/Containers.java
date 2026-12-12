package org.snippetsearcher.permissions;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A real Redis and a real Postgres, for the tests about what H2 can't play: consumer groups, {@code
 * ON CONFLICT}, {@code SKIP LOCKED}, concurrent transactions. The rest of the tests keep H2.
 *
 * <p>Each container starts on first use and is never stopped by JUnit (Testcontainers removes it
 * when the JVM exits): a Spring context outlives its test class in the test cache, and its
 * scheduler keeps polling until the JVM shuts down. Tests that use them say {@code
 * Testcontainers(disabledWithoutDocker = true)}, so they are skipped without Docker.
 */
public final class Containers {

  private Containers() {}

  /** Points {@code spring.data.redis} at the shared Redis container. */
  public static void redis(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", RedisHolder.CONTAINER::getHost);
    registry.add("spring.data.redis.port", () -> RedisHolder.CONTAINER.getMappedPort(6379));
  }

  /** Points {@code spring.datasource} at the shared Postgres container. */
  public static void postgres(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", PostgresHolder.CONTAINER::getJdbcUrl);
    registry.add("spring.datasource.username", PostgresHolder.CONTAINER::getUsername);
    registry.add("spring.datasource.password", PostgresHolder.CONTAINER::getPassword);
  }

  private static final class RedisHolder {

    static final GenericContainer<?> CONTAINER = start();

    private static GenericContainer<?> start() {
      GenericContainer<?> redis =
          new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
      redis.start();
      return redis;
    }
  }

  private static final class PostgresHolder {

    static final PostgreSQLContainer CONTAINER = start();

    private static PostgreSQLContainer start() {
      PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");
      postgres.start();
      return postgres;
    }
  }
}
