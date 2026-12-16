-- V82: a fraud hold is a property of the PHONE (2026-12-16, the bot-abuse review).
--
-- A customer's MAIN wallet is global per phone, but a hold was a status on ONE
-- per-tenant projection (loyalty_users.status = BLOCKED): the velocity rule
-- blocked the caller's account in the tenant of the attempt, and the same phone
-- kept spending the same wallet through its projection in every other tenant,
-- and could open new ones. A row here freezes the phone everywhere:
--   * every spend gate (UserService.spendabilityOf) refuses a held phone,
--     whatever its projection's status says;
--   * a projection created for a held phone is born BLOCKED;
--   * placing a hold marks the phone's ACTIVE and PENDING projections BLOCKED
--     (loyalty_users.status stays a cache of this fact, like V40's
--     registrations) and signs the phone out of every loyalty session.
-- Lifting it (the existing unblock, SUPER_ADMIN or support) deletes the row and
-- returns every BLOCKED projection of the phone to ACTIVE, or PENDING when the
-- phone is not registered. The history is in support_activity and the log.
--
-- No backfill: BLOCKED projections from before this migration stay as they
-- were (per tenant), so nothing changes for anyone at deploy.
CREATE TABLE phone_holds (
    phone_number VARCHAR(32)  PRIMARY KEY,
    kind         VARCHAR(16)  NOT NULL,
    held_at      TIMESTAMPTZ  NOT NULL,
    held_by      VARCHAR(254),
    tenant_id    UUID,
    note         VARCHAR(500),
    CONSTRAINT chk_phone_holds_kind CHECK (kind IN ('AUTOMATIC', 'MANUAL'))
);
