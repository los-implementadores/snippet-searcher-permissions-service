package org.snippetsearcher.permissions.core.sharing;

/**
 * What sharing did.
 *
 * @param grant the grant, new or the one that already existed
 * @param created whether this call created it (and published {@code access-granted})
 */
public record ShareResult(Grant grant, boolean created) {}
