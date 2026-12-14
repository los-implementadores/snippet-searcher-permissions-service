-- Who owns each snippet (core/sharing). Registered by the first snippet-saved and never changed.
-- deleted_at is a tombstone: snippet-deleted marks the row instead of removing it, so a late
-- snippet-saved (with several replicas the order is not guaranteed) can't bring a deleted snippet
-- back.
CREATE TABLE snippet_owner (
    snippet_id    UUID                     PRIMARY KEY,
    owner_id      VARCHAR(255)             NOT NULL,
    registered_at TIMESTAMP WITH TIME ZONE NOT NULL,
    deleted_at    TIMESTAMP WITH TIME ZONE
);
