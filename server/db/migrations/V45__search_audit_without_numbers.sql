-- Kagua server schema, version 45.
--
-- The portal's Users search no longer leaves phone numbers in the audit trail (release scope
-- row 73; Nathan, 15 December 2026, plan v2 decision 4).
--
-- WHY. Every search on the Users list writes an admin_audit line, action 'search-users', whose
-- detail is the search text as the admin typed it, trimmed (AdminRoutes.kt, unchanged since
-- the portal was added). An admin finding the account a deletion request names types its
-- number, so the trail kept that number beside the deletion, after the account itself had lost
-- it. From v0.7.3 the route writes "searched by phone number" for a phone-shaped search. This
-- migration writes the same words over every such line recorded before it.
--
-- PHONE-SHAPED, as isPhoneShaped in AuthDto.kt decides it: once spaces, brackets, dots and
-- hyphens are removed, one or more digits with an optional leading +. "Spaces" are Java's \s:
-- space, tab, line feed, vertical tab, form feed and carriage return, chr(32) and chr(9) to
-- chr(13) here. PostgreSQL's own \s reads the locale's idea of a space, which can differ, so the
-- six are named one by one. "0712 345 678", "+254712345678" and "0712" are replaced;
-- "Wanjiru" and "2020 Furniture" are not. No other action's lines are touched.
--
-- ROLLBACK. The replacement cannot be undone, by design: the numbers are gone from the table.
-- The backups still hold the old lines until each is removed or expires: the pre-deploy dump
-- tools/deploy.sh writes before applying this, the dumps of earlier deploys, and the daily
-- disk snapshots (admin-delete plan v2, section 11). Reverting the code is unaffected: the old
-- route writes the search as typed again, and nothing reads these details. To revert, revert
-- the code; the row 'V45__search_audit_without_numbers' in schema_migrations can stay.
--
-- A search made between this migration and the new jar's start, usually under a minute, is
-- written as typed by the old jar.
--
-- The server tests have no database, so the rule is proved by the self-test below, which
-- tools/deploy.sh runs in its rolled-back rehearsal, before the replacement itself. The
-- self-test runs the same statement on lines it adds and checks each one.

BEGIN;

DO $$
DECLARE
    replaced integer;
    kept     integer;
BEGIN
    BEGIN
        INSERT INTO admin_audit (admin_email, action, detail) VALUES
            ('v45-self-test', 'search-users', '0712 345 678'),
            ('v45-self-test', 'search-users', '+254712345678'),
            ('v45-self-test', 'search-users', '0712'),
            ('v45-self-test', 'search-users', '(0712)-345.678'),
            ('v45-self-test', 'search-users', '0712' || chr(9) || '345' || chr(11) || '678'),
            ('v45-self-test', 'search-users', 'Wanjiru'),
            ('v45-self-test', 'search-users', '2020 Furniture'),
            ('v45-self-test', 'search-users', '0712x'),
            ('v45-self-test', 'search-users', '++254712345678'),
            ('v45-self-test', 'search-users', '0712' || chr(160) || '345'),
            ('v45-self-test', 'create-invite', '0712345678');

        UPDATE admin_audit
           SET detail = 'searched by phone number'
         WHERE action = 'search-users'
           AND regexp_replace(detail, '[ ' || chr(9) || chr(10) || chr(11) || chr(12) || chr(13) || '().-]', '', 'g') ~ '^[+]?[0-9]+$';

        SELECT count(*) INTO replaced FROM admin_audit
         WHERE admin_email = 'v45-self-test' AND detail = 'searched by phone number';
        IF replaced <> 5 THEN
            RAISE EXCEPTION 'V45 self-test: % phone-shaped searches replaced, not 5', replaced;
        END IF;

        SELECT count(*) INTO kept FROM admin_audit
         WHERE admin_email = 'v45-self-test'
           AND detail IN ('Wanjiru', '2020 Furniture', '0712x', '++254712345678', '0712' || chr(160) || '345', '0712345678');
        IF kept <> 6 THEN
            RAISE EXCEPTION 'V45 self-test: % other lines kept as written, not 6', kept;
        END IF;

        RAISE EXCEPTION 'V45 self-test passed' USING ERRCODE = 'P0V45';
    EXCEPTION WHEN SQLSTATE 'P0V45' THEN
        -- Everything inside the block above, the replacement of real lines included, is
        -- rolled back. The replacement below is the one that stays.
        NULL;
    END;
END
$$;

UPDATE admin_audit
   SET detail = 'searched by phone number'
 WHERE action = 'search-users'
   AND regexp_replace(detail, '[ ' || chr(9) || chr(10) || chr(11) || chr(12) || chr(13) || '().-]', '', 'g') ~ '^[+]?[0-9]+$';

INSERT INTO schema_migrations (version) VALUES ('V45__search_audit_without_numbers')
    ON CONFLICT (version) DO NOTHING;

COMMIT;
