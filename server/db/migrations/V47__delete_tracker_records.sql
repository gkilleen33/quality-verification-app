-- Kagua server schema, version 47.
--
-- One reviewed SQL function for deleting a person's ExpenseLog records (release scope row 93;
-- Nathan, 15 December 2026), called by the server and by the restore step.
--
-- WHY. A restore from a backup brings back every ExpenseLog deletion made after the backup was
-- taken. tools/reapply-deletions.sh repeats them from the record of deletions kept off the
-- server, running SQL as postgres; it must run the same deletion the server runs, not
-- statements typed for the occasion. So the deletion moves here, from TrackerStore.deleteAll,
-- which now calls this function, unchanged in what it does:
--
--   1. the account's ExpenseLog lock, by the key every ExpenseLog write takes
--      ('tracker:' and the account's id, TrackerStore.lockAccount and
--      ConsentStore.agreeTrackerTerms), so an upload, an acceptance of the terms and a deletion
--      queue rather than interleave. The key is built from the id's text form, which is the form
--      the server passes everywhere (the id as the database prints it);
--   2. a withdrawal of sending, if the account's newest tracker_send row is an agreement, with
--      the app version given, which is NULL from the admin portal and the restore step (V46);
--   3. every tracker_transactions and tracker_unread_counts row of the account deleted;
--   4. one tracker_deletions row with the two counts and the app version.
--
-- It answers the counts and whether sending was withdrawn. anonymise_user is not redefined.
--
-- ROLLBACK. Revert the code first, so TrackerStore.deleteAll runs its own statements again, and
-- the restore step is not run. Then DROP FUNCTION delete_tracker_records(uuid, text, integer),
-- and delete 'V47__delete_tracker_records' from schema_migrations. Nothing else depends on it,
-- and it holds no data.
--
-- The server tests have no database, so the function is proved by the self-test below, which
-- tools/deploy.sh runs in its rolled-back rehearsal.

BEGIN;

CREATE FUNCTION delete_tracker_records(target uuid, account_audience text, deleting_app_version integer)
RETURNS TABLE (payments_deleted integer, daily_counts_deleted integer, sending_withdrawn boolean)
LANGUAGE plpgsql
AS $$
DECLARE
    withdrawals integer;
    payments    integer;
    days        integer;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('tracker:' || target::text, 0));

    INSERT INTO consents (user_id, kind, action, audience, app_version)
    SELECT target, 'tracker_send', 'withdrawn', account_audience, deleting_app_version
     WHERE (SELECT c.action FROM consents c
             WHERE c.user_id = target AND c.kind = 'tracker_send'
             ORDER BY c.id DESC LIMIT 1) = 'agreed';
    GET DIAGNOSTICS withdrawals = ROW_COUNT;

    DELETE FROM tracker_transactions WHERE user_id = target;
    GET DIAGNOSTICS payments = ROW_COUNT;

    DELETE FROM tracker_unread_counts WHERE user_id = target;
    GET DIAGNOSTICS days = ROW_COUNT;

    INSERT INTO tracker_deletions (user_id, transactions_deleted, unread_days_deleted, app_version)
    VALUES (target, payments, days, deleting_app_version);

    RETURN QUERY SELECT payments, days, withdrawals > 0;
END;
$$;

-- Self-test, against a throwaway Fundi Bora account with sending agreed, two payments and one
-- daily count. Everything is rolled back by the known error at the end.
DO $$
DECLARE
    probe     uuid := '00000000-0000-4000-8000-000000000470';
    bystander uuid := '00000000-0000-4000-8000-000000000471';
    result  record;
    left_rows integer;
BEGIN
    BEGIN
        INSERT INTO users (id, audience) VALUES (probe, 'fundi'), (bystander, 'fundi');
        INSERT INTO consents (user_id, kind, action, version, language, text_sha256, audience, app_version)
        VALUES (probe, 'tracker_send', 'agreed', '2026-12-15', 'en', repeat('a', 64), 'fundi', 4);
        INSERT INTO tracker_transactions (user_id, network, code, direction, tx_type, amount_kes, occurred_at, parser_version, app_version)
        VALUES (probe, 'mpesa', 'SKA1B2C3D4', 'out', 'send', 1500, now(), 1, 4),
               (probe, 'mpesa', 'SKA1B2C3D5', 'out', 'send', 200, now(), 1, 4),
               (bystander, 'mpesa', 'SKA1B2C3D6', 'out', 'send', 300, now(), 1, 4);
        INSERT INTO tracker_unread_counts (user_id, network, day, unread, parser_version, app_version)
        VALUES (probe, 'mpesa', '2026-12-01', 2, 1, 4);

        -- From the portal: no app version.
        SELECT * INTO result FROM delete_tracker_records(probe, 'fundi', NULL);
        IF result.payments_deleted <> 2 OR result.daily_counts_deleted <> 1 OR NOT result.sending_withdrawn THEN
            RAISE EXCEPTION 'V47 self-test: the first deletion answered %', result;
        END IF;
        SELECT count(*) INTO left_rows FROM tracker_transactions WHERE user_id = probe;
        IF left_rows <> 0 THEN
            RAISE EXCEPTION 'V47 self-test: % payments left after the deletion', left_rows;
        END IF;
        SELECT count(*) INTO left_rows FROM tracker_transactions WHERE user_id = bystander;
        IF left_rows <> 1 THEN
            RAISE EXCEPTION 'V47 self-test: another account lost its payments';
        END IF;
        IF (SELECT action FROM consents WHERE user_id = probe AND kind = 'tracker_send' ORDER BY id DESC LIMIT 1) <> 'withdrawn'
           OR (SELECT app_version FROM consents WHERE user_id = probe AND kind = 'tracker_send' ORDER BY id DESC LIMIT 1) IS NOT NULL THEN
            RAISE EXCEPTION 'V47 self-test: sending was not withdrawn without an app version';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM tracker_deletions WHERE user_id = probe
                        AND transactions_deleted = 2 AND unread_days_deleted = 1 AND app_version IS NULL) THEN
            RAISE EXCEPTION 'V47 self-test: the deletion was not recorded';
        END IF;

        -- Again, from the app, with its build: nothing left, no second withdrawal, a zero row.
        SELECT * INTO result FROM delete_tracker_records(probe, 'fundi', 4);
        IF result.payments_deleted <> 0 OR result.daily_counts_deleted <> 0 OR result.sending_withdrawn THEN
            RAISE EXCEPTION 'V47 self-test: the second deletion answered %', result;
        END IF;
        SELECT count(*) INTO left_rows FROM consents WHERE user_id = probe AND kind = 'tracker_send' AND action = 'withdrawn';
        IF left_rows <> 1 THEN
            RAISE EXCEPTION 'V47 self-test: % withdrawals of sending, not 1', left_rows;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM tracker_deletions WHERE user_id = probe
                        AND transactions_deleted = 0 AND unread_days_deleted = 0 AND app_version = 4) THEN
            RAISE EXCEPTION 'V47 self-test: the second deletion was not recorded with its build';
        END IF;

        RAISE EXCEPTION 'V47 self-test passed' USING ERRCODE = 'P0V47';
    EXCEPTION WHEN SQLSTATE 'P0V47' THEN
        -- Everything inside the block above, both accounts included, is rolled back.
        NULL;
    END;
END
$$;

INSERT INTO schema_migrations (version) VALUES ('V47__delete_tracker_records')
    ON CONFLICT (version) DO NOTHING;

COMMIT;
