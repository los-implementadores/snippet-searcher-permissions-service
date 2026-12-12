package org.snippetsearcher.permissions.feature.ownership.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The first time permissions starts, its consumer group is created from {@code 0-0}: the snippets
 * that already existed in snippets.out get their owners registered. A Redis of its own, with the
 * history written before the service starts. Skipped without Docker.
 */
@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:snippets-history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
          + "DB_CLOSE_DELAY=-1",
      "events.enabled=true",
      "events.poll-interval-ms=100",
      "events.consumer-name=test"
    })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class SnippetsHistoryTest {

  private static final UUID OLD_SNIPPET = UUID.randomUUID();
  private static final UUID OLD_DELETED = UUID.randomUUID();

  @Autowired private JdbcTemplate jdbc;

  @DynamicPropertySource
  static void redis(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", History.CONTAINER::getHost);
    registry.add("spring.data.redis.port", () -> History.CONTAINER.getMappedPort(6379));
  }

  @Test
  void theGroupStartsAtTheBeginningAndRegistersTheOwnersThatAlreadyExisted() {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              assertThat(owner(OLD_SNIPPET)).isEqualTo("auth0|ana|deleted=false");
              assertThat(owner(OLD_DELETED)).isEqualTo("auth0|beto|deleted=true");
            });
  }

  private String owner(UUID id) {
    return jdbc
        .query(
            "SELECT owner_id, deleted_at FROM snippet_owner WHERE snippet_id = ?",
            (row, index) ->
                row.getString("owner_id") + "|deleted=" + (row.getObject("deleted_at") != null),
            id)
        .stream()
        .findFirst()
        .orElse(null);
  }

  /** A Redis whose snippets.out already has history when the service starts. */
  private static final class History {

    static final GenericContainer<?> CONTAINER = start();

    private static GenericContainer<?> start() {
      GenericContainer<?> redis =
          new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
      redis.start();
      add(redis, "snippet-saved", OLD_SNIPPET, "auth0|ana");
      add(redis, "snippet-saved", OLD_DELETED, "auth0|beto");
      add(redis, "snippet-deleted", OLD_DELETED, "auth0|beto");
      return redis;
    }

    private static void add(GenericContainer<?> redis, String type, UUID id, String ownerId) {
      try {
        redis.execInContainer(
            "redis-cli",
            "XADD",
            "snippets.out",
            "*",
            "id",
            UUID.randomUUID().toString(),
            "type",
            type,
            "payload",
            "{\"snippetId\":\"" + id + "\",\"ownerId\":\"" + ownerId + "\"}");
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
  }
}
