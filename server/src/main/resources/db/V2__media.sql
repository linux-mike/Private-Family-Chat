-- Encrypted media files. The bytes live on disk under the media directory; the server cannot read them.
CREATE TABLE media (
    id          uuid PRIMARY KEY,
    owner       uuid REFERENCES users (id) ON DELETE SET NULL,   -- kept after a removal: recipients may not have fetched it yet
    size        bigint NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX media_owner ON media (owner);
CREATE INDEX media_created ON media (created_at);
