-- ============================================================
-- Chat service schema
-- ============================================================

CREATE TABLE IF NOT EXISTS messages (
    chat_id      BIGINT       PRIMARY KEY,
    room_id      INT          NOT NULL,
    user_id      VARCHAR(64)  NOT NULL,
    username     VARCHAR(64)  NOT NULL,
    message      TEXT         NOT NULL,
    message_type VARCHAR(16)  NOT NULL,
    server_id    VARCHAR(64)  NOT NULL,
    client_ip    VARCHAR(45)  NOT NULL,
    timestamp    TIMESTAMP    NOT NULL
);

-- Fetch all messages for a room in order
CREATE INDEX IF NOT EXISTS idx_messages_room_ts ON messages (room_id, timestamp);

-- User message history query
CREATE INDEX IF NOT EXISTS idx_messages_user_ts ON messages (user_id, timestamp);

-- Time-windowed analytics (messages per minute, active users)
CREATE INDEX IF NOT EXISTS idx_messages_ts ON messages (timestamp);

-- ============================================================

CREATE TABLE IF NOT EXISTS user_sessions (
    id             BIGSERIAL    PRIMARY KEY,
    user_id        VARCHAR(64)  NOT NULL,
    username       VARCHAR(64)  NOT NULL,
    room_id        INT          NOT NULL,
    server_id      VARCHAR(64)  NOT NULL,
    client_ip      VARCHAR(45)  NOT NULL,
    joined_at      TIMESTAMP    NOT NULL,
    left_at        TIMESTAMP,
    duration_secs  INT,

    -- Prevents duplicate JOIN events (SQS redelivery) from inserting twice
    UNIQUE (user_id, room_id, joined_at)
);

-- Look up active users in a room
CREATE INDEX IF NOT EXISTS idx_sessions_room_active ON user_sessions (room_id) WHERE left_at IS NULL;
