package org.snippetsearcher.permissions.core.sharing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.Containers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The rules that depend on Postgres itself ({@code ON CONFLICT}, row locks, concurrent
 * transactions), on a real one. Skipped without Docker.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class SharingPostgresTest {

  private static final String ANA = "auth0|ana";
  private static final String BETO = "auth0|beto";

  @Autowired private SharingService sharing;
  @Autowired private JdbcTemplate jdbc;

  private final UUID snippetId = UUID.randomUUID();

  @DynamicPropertySource
  static void postgres(DynamicPropertyRegistry registry) {
    Containers.postgres(registry);
  }

  @Test
  void sharingAtTheSameTimeCreatesOneGrantAndOneEvent() throws Exception {
    sharing.registerOwner(snippetId, ANA);
    ExecutorService executor = Executors.newFixedThreadPool(4);
    try {
      List<Callable<ShareResult>> shares =
          IntStream.range(0, 4)
              .<Callable<ShareResult>>mapToObj(i -> () -> sharing.share(ANA, snippetId, BETO))
              .toList();
      List<ShareResult> results = executor.invokeAll(shares).stream().map(this::get).toList();

      assertThat(results).filteredOn(ShareResult::created).hasSize(1);
      assertThat(results).extracting(ShareResult::grant).containsOnly(results.get(0).grant());
    } finally {
      executor.shutdownNow();
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_message WHERE type = 'access-granted'"
                    + " AND payload LIKE ?",
                Integer.class,
                "%" + snippetId + "%"))
        .isOne();
  }

  @Test
  void registeringAtTheSameTimeKeepsOneOwner() throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      List<OwnerRegistration> results =
          executor
              .invokeAll(
                  List.<Callable<OwnerRegistration>>of(
                      () -> sharing.registerOwner(snippetId, ANA),
                      () -> sharing.registerOwner(snippetId, ANA)))
              .stream()
              .map(this::get)
              .toList();

      assertThat(results)
          .containsExactlyInAnyOrder(
              OwnerRegistration.REGISTERED, OwnerRegistration.ALREADY_REGISTERED);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void theTombstoneHoldsOnPostgres() {
    sharing.registerOwner(snippetId, ANA);
    sharing.share(ANA, snippetId, BETO);

    sharing.deleteSnippet(snippetId, ANA);

    assertThat(sharing.registerOwner(snippetId, ANA)).isEqualTo(OwnerRegistration.DELETED);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM snippet_grant WHERE snippet_id = ?",
                Integer.class,
                snippetId))
        .isZero();
  }

  private <T> T get(Future<T> future) {
    try {
      return future.get();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
