package org.snippetsearcher.permissions.feature.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.core.shared.ResourceNotFoundException;
import org.snippetsearcher.permissions.core.sharing.SharingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * The wait holds no database connection: with a pool of 2 and 5 shares waiting at once for snippets
 * that never get registered, another share answers normally. If each wait kept its connection, that
 * share couldn't get one before Hikari's connection timeout.
 */
@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:pool-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
          + "DB_CLOSE_DELAY=-1",
      "spring.datasource.hikari.maximum-pool-size=2",
      "spring.datasource.hikari.connection-timeout=500",
      "sharing.owner-wait-timeout=3s",
      "sharing.owner-wait-interval=50ms"
    })
@ActiveProfiles("test")
class WaitDoesNotHoldConnectionsTest {

  private static final String ANA = "auth0|ana";

  @Autowired private ShareRequests shares;
  @Autowired private SharingService sharing;

  @Test
  void fiveWaitingSharesDoNotStopAnotherOne() throws Exception {
    UUID registered = UUID.randomUUID();
    sharing.registerOwner(registered, ANA);

    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> waiting =
          IntStream.range(0, 5)
              .<Future<?>>mapToObj(
                  i -> executor.submit(() -> shares.share(ANA, UUID.randomUUID(), "auth0|beto")))
              .toList();
      Thread.sleep(300);
      assertThat(waiting).noneMatch(Future::isDone);

      long start = System.nanoTime();
      assertThat(shares.share(ANA, registered, "auth0|carla").created()).isTrue();
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(500));

      for (Future<?> future : waiting) {
        assertThatThrownBy(future::get).hasCauseInstanceOf(ResourceNotFoundException.class);
      }
    }
  }
}
