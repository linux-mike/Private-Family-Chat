CREATE TABLE users (
    id             uuid PRIMARY KEY,
    display_name   text NOT NULL,
    about          text NOT NULL DEFAULT '',
    is_admin       boolean NOT NULL DEFAULT false,
    avatar         bytea,
    avatar_version int NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE devices (
    user_id         uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    device_id       int NOT NULL,
    registration_id int NOT NULL,
    identity_key    bytea NOT NULL,
    token_hash      bytea NOT NULL UNIQUE,
    created_at      timestamptz NOT NULL DEFAULT now(),
    last_seen_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, device_id)
);

CREATE TABLE signed_prekeys (
    user_id    uuid NOT NULL,
    device_id  int NOT NULL,
    key_id     int NOT NULL,
    public_key bytea NOT NULL,
    signature  bytea NOT NULL,
    PRIMARY KEY (user_id, device_id),
    FOREIGN KEY (user_id, device_id) REFERENCES devices (user_id, device_id) ON DELETE CASCADE
);

CREATE TABLE kyber_prekeys (
    user_id     uuid NOT NULL,
    device_id   int NOT NULL,
    key_id      int NOT NULL,
    public_key  bytea NOT NULL,
    signature   bytea NOT NULL,
    last_resort boolean NOT NULL,
    PRIMARY KEY (user_id, device_id, key_id),
    FOREIGN KEY (user_id, device_id) REFERENCES devices (user_id, device_id) ON DELETE CASCADE
);

CREATE TABLE one_time_prekeys (
    user_id    uuid NOT NULL,
    device_id  int NOT NULL,
    key_id     int NOT NULL,
    public_key bytea NOT NULL,
    PRIMARY KEY (user_id, device_id, key_id),
    FOREIGN KEY (user_id, device_id) REFERENCES devices (user_id, device_id) ON DELETE CASCADE
);

CREATE TABLE invites (
    code       text PRIMARY KEY,
    kind       text NOT NULL,
    created_by uuid REFERENCES users (id) ON DELETE SET NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_by    uuid REFERENCES users (id) ON DELETE SET NULL,
    used_at    timestamptz
);

CREATE TABLE envelopes (
    id            bigserial PRIMARY KEY,
    to_user       uuid NOT NULL,
    to_device     int NOT NULL,
    from_user     uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    from_device   int NOT NULL,
    client_msg_id text NOT NULL,
    type          smallint NOT NULL,
    ciphertext    bytea NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (to_user, to_device) REFERENCES devices (user_id, device_id) ON DELETE CASCADE,
    UNIQUE (from_user, from_device, client_msg_id)
);
CREATE INDEX envelopes_recipient ON envelopes (to_user, to_device, id);
CREATE INDEX envelopes_created ON envelopes (created_at);
