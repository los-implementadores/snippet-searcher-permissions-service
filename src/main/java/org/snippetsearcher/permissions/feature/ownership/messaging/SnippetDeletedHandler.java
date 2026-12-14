package org.snippetsearcher.permissions.feature.ownership.messaging;

import org.snippetsearcher.permissions.core.sharing.SharingService;
import org.snippetsearcher.permissions.messaging.MessageHandler;
import org.springframework.stereotype.Component;

/** Marks a deleted snippet's tombstone and removes its grants. */
@Component
class SnippetDeletedHandler implements MessageHandler<SnippetDeleted> {

  private final SharingService sharing;

  SnippetDeletedHandler(SharingService sharing) {
    this.sharing = sharing;
  }

  @Override
  public String type() {
    return SnippetDeleted.TYPE;
  }

  @Override
  public Class<SnippetDeleted> payloadType() {
    return SnippetDeleted.class;
  }

  @Override
  public void handle(SnippetDeleted payload) {
    sharing.deleteSnippet(payload.snippetId(), payload.ownerId());
  }
}
