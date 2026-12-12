package org.snippetsearcher.permissions.feature.sharing;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.snippetsearcher.permissions.core.sharing.ShareResult;
import org.snippetsearcher.permissions.core.sharing.SharingService;
import org.springframework.stereotype.Service;

/**
 * A share as the user asks for it, with read-your-writes: the owner creates a snippet in the
 * snippets service and shares it right away here, where the owners come from {@code snippet-saved}
 * and can be a few hundred milliseconds behind. Knowing exactly which write it has to see (that
 * snippet's {@code snippet-saved}), it waits for it, up to a limit.
 *
 * <ul>
 *   <li>It only waits if the snippet is not known at all. A registered snippet follows the rules
 *       right away, and a deleted one is a 404 right away.
 *   <li>It looks at the owners table every {@code sharing.owner-wait-interval}, up to {@code
 *       sharing.owner-wait-timeout}. If the owner shows up, it shares; if not, the share answers
 *       404.
 *   <li>It waits outside any transaction and without holding a database connection: each look is a
 *       short query of its own, and the share's transaction opens only once the owner is there. On
 *       a virtual thread, waiting doesn't hold an operating system thread either.
 *   <li>Every wait logs a line and is recorded in the {@code sharing.owner.wait} timer (tag {@code
 *       outcome}: {@code registered} or {@code timeout}), so a growing lag shows up.
 * </ul>
 */
@Service
public class ShareRequests {

  private static final Logger LOGGER = LoggerFactory.getLogger(ShareRequests.class);
  static final String WAIT_METRIC = "sharing.owner.wait";

  private final SharingService sharing;
  private final SharingProperties properties;
  private final MeterRegistry meters;

  public ShareRequests(SharingService sharing, SharingProperties properties, MeterRegistry meters) {
    this.sharing = sharing;
    this.properties = properties;
    this.meters = meters;
  }

  /** Shares the snippet, waiting first for its owner if the snippet is not registered yet. */
  public ShareResult share(String callerId, UUID snippetId, String userId) {
    if (!sharing.isKnown(snippetId)) {
      waitForOwner(snippetId);
    }
    return sharing.share(callerId, snippetId, userId);
  }

  private void waitForOwner(UUID snippetId) {
    long start = System.nanoTime();
    long deadline = start + properties.ownerWaitTimeout().toNanos();
    boolean known = false;
    while (!known && System.nanoTime() < deadline) {
      sleep(properties.ownerWaitInterval());
      known = sharing.isKnown(snippetId);
    }
    long waited = System.nanoTime() - start;
    LOGGER.info(
        "waited for owner registration, snippetId={}, waitedMs={}, registered={}",
        snippetId,
        TimeUnit.NANOSECONDS.toMillis(waited),
        known);
    Timer.builder(WAIT_METRIC)
        .description("Shares that waited for the snippet-saved of their snippet")
        .tag("outcome", known ? "registered" : "timeout")
        .register(meters)
        .record(waited, TimeUnit.NANOSECONDS);
  }

  private static void sleep(Duration interval) {
    try {
      Thread.sleep(interval);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for the snippet's owner", e);
    }
  }
}
