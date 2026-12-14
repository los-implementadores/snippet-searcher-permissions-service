package org.snippetsearcher.permissions.feature.sharing;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The read-your-writes wait of {@link ShareRequests}.
 *
 * @param ownerWaitTimeout how long a share waits for the snippet-saved of a snippet that is not
 *     registered yet before answering 404
 * @param ownerWaitInterval how often it looks at the owners table meanwhile
 */
@ConfigurationProperties("sharing")
public record SharingProperties(
    @DefaultValue("2s") Duration ownerWaitTimeout,
    @DefaultValue("100ms") Duration ownerWaitInterval) {}
