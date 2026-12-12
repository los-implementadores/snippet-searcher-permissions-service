-- Ids of the inbound messages already handled, so a redelivered message is skipped. Written in the
-- same transaction as the handler's changes.
CREATE TABLE processed_message (
    message_id   VARCHAR(200)             PRIMARY KEY,
    processed_at TIMESTAMP WITH TIME ZONE NOT NULL
);
