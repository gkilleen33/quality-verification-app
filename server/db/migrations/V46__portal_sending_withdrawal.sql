-- Kagua server schema, version 46.
--
-- "Delete ExpenseLog records" in the admin portal (release scope row 89; Nathan, 15 December
-- 2026): a withdrawal of sending that names no app version.
--
-- WHY. The portal deletes a person's ExpenseLog records on their emailed request, as the app's
-- own "Delete my records from the server" does (TrackerStore.deleteAll), and withdraws their
-- agreement to send in the same transaction, so the next upload does not refill what was
-- deleted. The app's withdrawal records the build that made it; the portal's has no build, and
-- copying the version of the person's earlier agreement would record something false. V28 made
-- consents.app_version NOT NULL. tracker_deletions.app_version is already optional (V33).
--
-- WHAT CHANGES. consents only. app_version becomes optional, and the CHECK
-- consents_app_version_positive is replaced so that an empty app version is allowed on a
-- withdrawal of tracker_send alone; every other row still needs a positive version. The first
-- branch names IS NOT NULL because a CHECK passes when its test is unknown: V28's
-- app_version > 0 alone would let an empty version through on every row once the column is
-- optional. anonymise_user is not redefined, and no row is written or changed.
--
-- WHO READS IT. No Kotlin code reads consents.app_version: ConsentStore reads kind, action and
-- version, and the data API has no consent route. Research reads portal deletions through
-- /api/v1/tracker-deletions, whose app_version is already optional.
--
-- ROLLBACK. Revert the code first. Then, if no withdrawal without an app version has been
-- written, restore V28's CHECK, set app_version back to NOT NULL, and delete
-- 'V46__portal_sending_withdrawal' from schema_migrations. Once one has been written, setting
-- NOT NULL fails, and the table's append-only trigger forbids changing the row (V28). The
-- column then stays optional with this CHECK; the reverted code never writes an empty version,
-- so it is unaffected.
--
-- The server tests have no database, so the CHECK is proved by the self-test below, which
-- tools/deploy.sh runs in its rolled-back rehearsal.

BEGIN;

ALTER TABLE consents ALTER COLUMN app_version DROP NOT NULL;

ALTER TABLE consents DROP CONSTRAINT consents_app_version_positive;
ALTER TABLE consents ADD CONSTRAINT consents_app_version_positive
    CHECK ((app_version IS NOT NULL AND app_version > 0) OR (app_version IS NULL AND action = 'withdrawn' AND kind = 'tracker_send'));

-- Self-test of the CHECK, against a throwaway Fundi Bora account. Each refusal rolls back only
-- its own block; the whole test ends by raising a known error, so the account and its rows
-- never outlive it.
DO $$
DECLARE
    probe   uuid := '00000000-0000-4000-8000-000000000460';
    refused boolean;
BEGIN
    BEGIN
        INSERT INTO users (id, audience) VALUES (probe, 'fundi');

        -- 1. A withdrawal of sending with no app version, as the portal writes: accepted.
        INSERT INTO consents (user_id, kind, action, audience, app_version)
        VALUES (probe, 'tracker_send', 'withdrawn', 'fundi', NULL);

        -- 2. An agreement with no app version: refused.
        refused := false;
        BEGIN
            INSERT INTO consents (user_id, kind, action, version, language, text_sha256, audience, app_version)
            VALUES (probe, 'tracker_send', 'agreed', '2026-12-11', 'en', repeat('a', 64), 'fundi', NULL);
        EXCEPTION WHEN check_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V46 self-test: consents accepted an agreement with no app version';
        END IF;

        -- 3. A withdrawal of another kind with no app version: refused.
        refused := false;
        BEGIN
            INSERT INTO consents (user_id, kind, action, audience, app_version)
            VALUES (probe, 'tracker_read', 'withdrawn', 'fundi', NULL);
        EXCEPTION WHEN check_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V46 self-test: consents accepted a withdrawal of tracker_read with no app version';
        END IF;

        -- 4. A withdrawal of sending with an app version, as the app writes: still accepted.
        INSERT INTO consents (user_id, kind, action, audience, app_version)
        VALUES (probe, 'tracker_send', 'withdrawn', 'fundi', 3);

        RAISE EXCEPTION 'V46 self-test passed' USING ERRCODE = 'P0V46';
    EXCEPTION WHEN SQLSTATE 'P0V46' THEN
        -- Everything inside the block above, the probe account included, is rolled back.
        NULL;
    END;
END
$$;

INSERT INTO schema_migrations (version) VALUES ('V46__portal_sending_withdrawal')
    ON CONFLICT (version) DO NOTHING;

COMMIT;
