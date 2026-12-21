-- A file sent to a group is fetched by several people: it stays until that many different members have confirmed.
ALTER TABLE media ADD COLUMN readers integer NOT NULL DEFAULT 1;
CREATE TABLE media_done (
    media_id  uuid NOT NULL REFERENCES media (id) ON DELETE CASCADE,
    user_id   uuid NOT NULL,
    PRIMARY KEY (media_id, user_id)
);
