package org.snippetsearcher.permissions.core.sharing;

/** What registering the owner of a snippet did. */
public enum OwnerRegistration {
  /** The snippet was new: its owner is registered. */
  REGISTERED,
  /** The snippet was already registered with that owner: nothing changed. */
  ALREADY_REGISTERED,
  /** The snippet was already registered with another owner: nothing changed, and it is logged. */
  OWNER_MISMATCH,
  /** The snippet was deleted: it stays deleted. */
  DELETED
}
