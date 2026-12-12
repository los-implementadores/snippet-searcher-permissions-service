-- Who can read each snippet besides its owner (core/sharing). A grant means one thing: the user
-- can read the snippet and its tests. The primary key makes sharing twice a no-op.
CREATE TABLE snippet_grant (
    snippet_id UUID                     NOT NULL REFERENCES snippet_owner (snippet_id),
    user_id    VARCHAR(255)             NOT NULL,
    granted_by VARCHAR(255)             NOT NULL,
    granted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (snippet_id, user_id)
);
