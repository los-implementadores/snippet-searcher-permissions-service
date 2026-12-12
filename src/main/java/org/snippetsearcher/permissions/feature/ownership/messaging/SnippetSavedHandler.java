package org.snippetsearcher.permissions.feature.ownership.messaging;

import org.snippetsearcher.permissions.core.sharing.SharingService;
import org.snippetsearcher.permissions.messaging.MessageHandler;
import org.springframework.stereotype.Component;

/**
 * Registers the owner of a new snippet. {@code snippet-saved} comes on every edit too, and from a
 * deleted snippet if it arrives late: {@link SharingService#registerOwner} leaves those as they
 * are.
 */
@Component
class SnippetSavedHandler implements MessageHandler<SnippetSaved> {

  private final SharingService sharing;

  SnippetSavedHandler(SharingService sharing) {
    this.sharing = sharing;
  }

  @Override
  public String type() {
    return SnippetSaved.TYPE;
  }

  @Override
  public Class<SnippetSaved> payloadType() {
    return SnippetSaved.class;
  }

  @Override
  public void handle(SnippetSaved payload) {
    sharing.registerOwner(payload.snippetId(), payload.ownerId());
  }
}
