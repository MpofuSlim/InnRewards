-- FC-83: one phone proof opens one refresh chain.
--
-- POST /loyalty/session/exchange used to accept any live loyalty access token,
-- so one captured 12-hour token could open any number of independent chains,
-- each renewable for 90 days. The exchange now records the SHA-256 of the
-- presenting token's jti on the chain's first row, and refuses a token whose
-- jti is already recorded.
--
-- Nullable: successor rows and chains opened before this migration carry none.
-- The unique index is partial, so those NULLs never collide. It is the backstop
-- behind the service's own check (taken under the phone's advisory lock).
ALTER TABLE loyalty_refresh_tokens ADD COLUMN origin_jti_hash VARCHAR(64);

CREATE UNIQUE INDEX uq_loyalty_refresh_origin_jti
    ON loyalty_refresh_tokens (origin_jti_hash)
    WHERE origin_jti_hash IS NOT NULL;
