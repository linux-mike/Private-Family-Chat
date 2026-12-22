-- Who has blocked whom. The phone of the one who blocks keeps the list and sends all of it; the server needs it for
-- one thing only: between the two, neither is shown whether the other is online or when they were last seen.
CREATE TABLE blocks (
    user_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    blocked_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, blocked_id)
);
