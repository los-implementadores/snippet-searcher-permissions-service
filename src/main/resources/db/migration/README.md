Flyway migrations: `V1__create_<table>.sql`, `V2__...`. Never edit one that already ran in dev or
prod; add a new one instead.

`V1` and `V2` are the tables of `messaging/` (`outbox_message` and `processed_message`). The
service's own tables start at `V3`.
