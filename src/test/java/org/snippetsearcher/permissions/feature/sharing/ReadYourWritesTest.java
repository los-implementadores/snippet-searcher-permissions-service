package org.snippetsearcher.permissions.feature.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.snippetsearcher.permissions.core.shared.ResourceNotFoundException;
import org.snippetsearcher.permissions.core.sharing.ShareResult;
import org.snippetsearcher.permissions.core.sharing.SharingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Read-your-writes: the owner shares a snippet whose snippet-saved hasn't been processed yet. The
 * share waits for it, up to the timeout, and only when the snippet is not known at all.
 */
@SpringBootTest(
    properties = {"sharing.owner-wait-timeout=1500ms", "sharing.owner-wait-interval=50ms"})
@ActiveProfiles("test")
class ReadYourWritesTest {

  private static final String ANA = "auth0|ana";
  private static final String BETO = "auth0|beto";

  @Autowired private ShareRequests shares;
  @Autowired private SharingService sharing;
  @Autowired private MeterRegistry meters;

  private final UUID snippetId = UUID.randomUUID();

  @Test
  void theSnippetSavedArrivesDuringTheWaitAndTheShareIsCreated() {
    CompletableFuture.runAsync(
        () -> sharing.registerOwner(snippetId, ANA),
        CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS));

    long start = System.nanoTime();
    ShareResult result = shares.share(ANA, snippetId, BETO);

    assertThat(result.created()).isTrue();
    assertThat(elapsed(start)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
    assertThat(waits("registered")).isPositive();
  }

  @Test
  void theSnippetSavedNeverArrivesAndItIsNotFoundWhenTheTimeoutEnds() {
    long start = System.nanoTime();

    assertThatThrownBy(() -> shares.share(ANA, snippetId, BETO))
        .isInstanceOf(ResourceNotFoundException.class);

    assertThat(elapsed(start)).isGreaterThanOrEqualTo(Duration.ofMillis(1500));
    assertThat(waits("timeout")).isPositive();
  }

  @Test
  void aDeletedSnippetIsNotFoundWithoutWaiting() {
    sharing.registerOwner(snippetId, ANA);
    sharing.deleteSnippet(snippetId, ANA);

    long start = System.nanoTime();
    assertThatThrownBy(() -> shares.share(ANA, snippetId, BETO))
        .isInstanceOf(ResourceNotFoundException.class);

    assertThat(elapsed(start)).isLessThan(Duration.ofMillis(500));
  }

  @Test
  void aRegisteredSnippetDoesNotWait() {
    sharing.registerOwner(snippetId, ANA);

    long start = System.nanoTime();
    shares.share(ANA, snippetId, BETO);

    assertThat(elapsed(start)).isLessThan(Duration.ofMillis(500));
  }

  private long waits(String outcome) {
    var timer = meters.find(ShareRequests.WAIT_METRIC).tag("outcome", outcome).timer();
    return timer == null ? 0 : timer.count();
  }

  private static Duration elapsed(long start) {
    return Duration.ofNanos(System.nanoTime() - start);
  }
}
