-- Kagua server schema, version 48.
--
-- Reports of a problem with a reply Claude wrote (release scope row 102; Nathan, 17 December
-- 2026). Google Play's AI-Generated Content policy says an app that generates content with AI
-- "must contain in-app user reporting or flagging features that allow users to report or flag
-- offensive content to developers without needing to exit the app". Kagua and Fundi Bora v0.7.4
-- put a "Report a problem" control under every reply Claude wrote; the phone sends each report to
-- POST /v1/ai-reports, and the server keeps it here. DIL reads them on the admin portal's "AI
-- reply reports" page and through GET /api/v1/ai-reports.
--
-- Named ai_reply_reports, not reports: V32's reports table holds the customer reports a shop or
-- fundi shares.
--
-- ONE REPORT PER ACCOUNT PER REPLY. The id is a uuid the phone makes, so a phone that sends again
-- after a lost reply records nothing new: the server inserts with ON CONFLICT DO NOTHING and
-- answers "already reported". The unique constraint on (user_id, message_id) holds one report per
-- account per reply whatever id a second report carries.
--
-- WHICH REPLY. The phone's id for a reply is its own, not the server's (ReplyTranslation.keyOf),
-- so the phone names the reply by its id and by the SHA-256 of its text. The server's insert
-- takes the reply Claude wrote in the session with that id or, failing that, the first one with
-- that text, as V41's translations name a reply; message_id holds the server's id.
--
-- WHAT IS CHECKED. The reason (AiReportReason in shared/), the language the reply was shown in
-- (en or sw, as V41's translations), the audience, and the note's length, at most 1,000
-- characters, by CHECKs. audience has no default: every insert names it, from the account's own
-- users row. That the session is the account's own, not deleted on the phone, and of an account
-- not deleted, and that the reply is in that session and written by Claude (role ASSISTANT), is
-- part of the server's insert, since a CHECK cannot read another table; the first self-test runs
-- that insert.
--
-- NEVER SENT TO CLAUDE. Nothing that builds a request reads this table, no column is added to
-- messages or sessions, and a report adds no message to its session.
--
-- Not append-only: a client-deleted session is purged after seven days, and the purge takes its
-- reports with it (ON DELETE CASCADE), as V36 does with a tester's answer.
--
-- DELETION. The note is free text a person typed and may name somebody, so anonymise_user is
-- redefined: V43's definition, the newest (V44 to V47 do not redefine it), copied whole, plus one
-- statement that sets note to null on the account's reports. The reason, the language shown, the
-- reply and the time stay, as V36 keeps a tester's answer. user_id is ON DELETE SET NULL as in
-- V36, but anonymise_user keeps the users row, and a users row deleted outright would take its
-- sessions, and so their reports, with it.
--
-- KNOWN LIMITS. Two replies in one session with exactly the same text are one reply to a report
-- that names it by its text: the first is taken, as V41's translations take it.
--
-- A report and the account's deletion at the same moment (from the portal, say, while the phone
-- syncs) cannot leave a note behind: the insert takes FOR SHARE on the account's users row, which
-- anonymise_user updates before it clears the notes. An insert that locks first commits before
-- that update, so the clearing below sees its note; one that waits re-reads deleted_at, finds it
-- set, and stores nothing.
--
-- ROLLBACK. Revert the code first: the route, the portal page and the data API name the table.
-- Then run V43's CREATE OR REPLACE of anonymise_user again, as it stands in V43, DROP TABLE
-- ai_reply_reports, and delete 'V48__ai_reply_reports' from schema_migrations. The reports go
-- with the table; nothing else refers to it. Reverting the code and keeping the table is safe:
-- the old code never reads it, and phones on 0.7.4 keep their unsent reports until the route
-- answers again.
--
-- The server tests have no database, so the constraints, the insert and the deletion are proved
-- by the self-tests below, which the deploy runs in its rolled-back rehearsal. Each counts only
-- rows it made. Country code 999 is assigned to nobody (V31).

BEGIN;

CREATE TABLE ai_reply_reports (
    -- Made by the phone, so a report sent again records nothing new.
    id             uuid PRIMARY KEY,
    user_id        uuid REFERENCES users(id) ON DELETE SET NULL,
    session_id     uuid NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
    -- The reply Claude wrote that the report is about.
    message_id     uuid NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    audience       text NOT NULL,
    reason         text NOT NULL,
    shown_language text NOT NULL,
    -- Cleared on deletion.
    note           text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ai_reply_reports_one_per_reply UNIQUE (user_id, message_id),
    CONSTRAINT ai_reply_reports_audience_known
        CHECK (audience IN ('buyer', 'fundi')),
    CONSTRAINT ai_reply_reports_reason_known
        CHECK (reason IN ('offensive', 'wrong', 'other')),
    CONSTRAINT ai_reply_reports_language_known
        CHECK (shown_language IN ('en', 'sw')),
    CONSTRAINT ai_reply_reports_note_length
        CHECK (note IS NULL OR char_length(note) <= 1000)
);

-- The portal lists newest first and counts the last seven days; the purge deletes by session.
CREATE INDEX ai_reply_reports_created_idx ON ai_reply_reports (created_at DESC);
CREATE INDEX ai_reply_reports_session_idx ON ai_reply_reports (session_id);

-- Self-test of the table and of the server's insert, before anonymise_user is redefined below:
-- MigrationsTest reads every UPDATE and DELETE after that definition as part of the function.
-- Everything is rolled back by the known error at the end.
DO $$
DECLARE
    fundi_user   uuid := '00000000-0000-4000-8000-000000000480';
    other_user   uuid := '00000000-0000-4000-8000-000000000481';
    session      uuid := '00000000-0000-4000-8000-000000000482';
    question     uuid := '00000000-0000-4000-8000-000000000483';
    reply        uuid := '00000000-0000-4000-8000-000000000484';
    -- A second reply nobody reports until the access checks below, so only the check under test
    -- can stop each of their inserts, never the one-report-per-reply rule.
    reply_two    uuid := '00000000-0000-4000-8000-00000000048f';
    -- The phone's own id for [reply], which the server has never seen.
    phone_reply  uuid := '00000000-0000-4000-8000-000000000490';
    report_one   uuid := '00000000-0000-4000-8000-000000000485';
    report_two   uuid := '00000000-0000-4000-8000-000000000486';
    reply_sha    text := encode(sha256(convert_to('self-test reply', 'UTF8')), 'hex');
    question_sha text := encode(sha256(convert_to('self-test question', 'UTF8')), 'hex');
    made         integer;
    refused      boolean;
BEGIN
    BEGIN
        INSERT INTO users (id, audience) VALUES (fundi_user, 'fundi'), (other_user, 'fundi');
        INSERT INTO sessions (id, user_id, item_type_id, audience) VALUES (session, fundi_user, 'wooden-table', 'fundi');
        INSERT INTO messages (id, session_id, role, text, ordinal)
        VALUES (question, session, 'USER', 'self-test question', 0),
               (reply, session, 'ASSISTANT', 'self-test reply', 1),
               (reply_two, session, 'ASSISTANT', 'self-test second reply', 2);

        -- The server's insert (PostgresAiReportStore.INSERT_REPORT), naming the reply by the
        -- phone's own id and its text's hash, run twice with the same report id, as a phone
        -- sending again after a lost reply would: one report, on the server's reply.
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_one::uuid, s.user_id, s.id, m.id, 'fundi', 'wrong', 'sw', 'self-test note'
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = phone_reply::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = reply_sha)
               order by (r.id = phone_reply::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = fundi_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_one::uuid, s.user_id, s.id, m.id, 'fundi', 'wrong', 'sw', 'self-test note'
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = phone_reply::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = reply_sha)
               order by (r.id = phone_reply::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = fundi_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        SELECT count(*) INTO made FROM ai_reply_reports WHERE session_id = session;
        IF made <> 1 THEN
            RAISE EXCEPTION 'V48 self-test: the same report sent twice made % rows, not 1', made;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_one AND message_id = reply) THEN
            RAISE EXCEPTION 'V48 self-test: the reply named by its text was not the server''s reply';
        END IF;

        -- The same reply named by the server's id, with a new report id: nothing new is stored.
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_two::uuid, s.user_id, s.id, m.id, 'fundi', 'offensive', 'en', null
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = reply::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = null)
               order by (r.id = reply::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = fundi_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        IF EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_two) THEN
            RAISE EXCEPTION 'V48 self-test: a second report on the same reply was stored';
        END IF;

        -- Written straight in, a second report on the same reply is refused by the constraint.
        refused := false;
        BEGIN
            INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language)
            VALUES (report_two, fundi_user, session, reply, 'fundi', 'offensive', 'en');
        EXCEPTION WHEN unique_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V48 self-test: a second report on the same reply was accepted';
        END IF;

        -- The insert stores nothing on the message the user wrote, by its id or its text.
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_two::uuid, s.user_id, s.id, m.id, 'fundi', 'other', 'en', null
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = question::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = question_sha)
               order by (r.id = question::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = fundi_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        IF EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_two) THEN
            RAISE EXCEPTION 'V48 self-test: a report on the user''s own message was stored';
        END IF;

        -- Nor on a reply in another account's session: reply_two is unreported, so only the
        -- ownership check can stop it.
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_two::uuid, s.user_id, s.id, m.id, 'fundi', 'other', 'en', null
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = reply_two::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = null)
               order by (r.id = reply_two::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = other_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        IF EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_two) THEN
            RAISE EXCEPTION 'V48 self-test: a report on another account''s session was stored';
        END IF;

        -- An unknown reason, an unknown language, a note of 1,001 characters, and no audience.
        refused := false;
        BEGIN
            INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language)
            VALUES (report_two, other_user, session, reply, 'fundi', 'rude', 'en');
        EXCEPTION WHEN check_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V48 self-test: an unknown reason was accepted';
        END IF;

        refused := false;
        BEGIN
            INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language)
            VALUES (report_two, other_user, session, reply, 'fundi', 'wrong', 'fr');
        EXCEPTION WHEN check_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V48 self-test: an unknown language was accepted';
        END IF;

        refused := false;
        BEGIN
            INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
            VALUES (report_two, other_user, session, reply, 'fundi', 'wrong', 'en', repeat('a', 1001));
        EXCEPTION WHEN check_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V48 self-test: a note of 1,001 characters was accepted';
        END IF;

        refused := false;
        BEGIN
            INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, reason, shown_language)
            VALUES (report_two, other_user, session, reply, 'wrong', 'en');
        EXCEPTION WHEN not_null_violation THEN
            refused := true;
        END;
        IF NOT refused THEN
            RAISE EXCEPTION 'V48 self-test: a report without an audience was accepted';
        END IF;

        -- A note of exactly 1,000 characters fits (on reply, by other_user). Removed again, so the
        -- checks below start from report_one alone.
        INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        VALUES (report_two, other_user, session, reply, 'fundi', 'wrong', 'en', repeat('a', 1000));
        DELETE FROM ai_reply_reports WHERE id = report_two;

        -- Once the session is deleted on the phone, the insert stores nothing on reply_two, which
        -- nobody has reported, so only the deletion can stop it.
        UPDATE sessions SET client_deleted_at = now() WHERE id = session;
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_two::uuid, s.user_id, s.id, m.id, 'fundi', 'other', 'en', null
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = reply_two::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = null)
               order by (r.id = reply_two::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = fundi_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        IF EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_two) THEN
            RAISE EXCEPTION 'V48 self-test: a report on a session deleted on the phone was stored';
        END IF;

        -- Nor once the account is deleted, even with the session restored: a note sent as
        -- anonymise_user runs would otherwise outlive it.
        UPDATE sessions SET client_deleted_at = NULL WHERE id = session;
        UPDATE users SET deleted_at = now() WHERE id = fundi_user;
        insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        select report_two::uuid, s.user_id, s.id, m.id, 'fundi', 'other', 'en', 'self-test note'
          from sessions s
          join users u on u.id = s.user_id and u.deleted_at is null
          join lateral (
              select r.id from messages r
               where r.session_id = s.id and r.role = 'ASSISTANT'
                 and (r.id = reply_two::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = null)
               order by (r.id = reply_two::uuid) desc, r.ordinal
               limit 1
          ) m on true
         where s.id = session::uuid and s.user_id = fundi_user::uuid and s.client_deleted_at is null
           for share of u
        on conflict do nothing;
        IF EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_two) THEN
            RAISE EXCEPTION 'V48 self-test: a report from a deleted account was stored';
        END IF;

        -- The purge of a client-deleted session takes its reports with it. Deleting the session
        -- deletes its messages too, so either cascade (session_id or message_id) removes them;
        -- this checks the outcome, not which one.
        DELETE FROM sessions WHERE id = session;
        IF EXISTS (SELECT 1 FROM ai_reply_reports WHERE session_id = session) THEN
            RAISE EXCEPTION 'V48 self-test: a report outlived its session';
        END IF;

        RAISE EXCEPTION 'V48 self-test passed' USING ERRCODE = 'P0V48';
    EXCEPTION WHEN SQLSTATE 'P0V48' THEN
        -- Everything inside the block above, every account included, is rolled back.
        NULL;
    END;
END
$$;

-- As V43, plus one statement: the notes on the account's AI reply reports (V48), set to null.
CREATE OR REPLACE FUNCTION anonymise_user(target uuid)
RETURNS boolean
LANGUAGE plpgsql
AS $$
DECLARE
    affected integer;
BEGIN
    -- The code this account registered with. Revoked before the statement below blanks
    -- users.invite_code, which is the only link to it and the only thing keeping it single
    -- use. The unique index on that column means no other account holds the same code.
    UPDATE invite_codes SET
        revoked_at = now()
    WHERE revoked_at IS NULL
      AND code IN (
          SELECT u.invite_code FROM users u
           WHERE u.id = target
      );

    UPDATE users SET
        -- The identifier and the credential. Null rather than a placeholder: the unique
        -- index on phone is partial, so nulls do not collide.
        phone                        = NULL,
        -- The number as it was before V21 rewrote it: still somebody's number.
        phone_as_entered             = NULL,
        password_hash                = NULL,
        password_set_at              = NULL,
        display_name                 = NULL,
        business_name                = NULL,
        -- A point plus its accuracy locates a specific workshop, which is as identifying
        -- as the name above it.
        business_location            = NULL,
        business_location_accuracy_m = NULL,
        business_location_at         = NULL,
        -- The code's label often names the person it was handed to.
        invite_code                  = NULL,
        label                        = NULL,
        deleted_at                   = COALESCE(deleted_at, now()),
        anonymised_at                = now()
    WHERE id = target AND anonymised_at IS NULL;

    GET DIAGNOSTICS affected = ROW_COUNT;

    -- Where this account's assessments happened. Cleared for the same reason as the
    -- premises above: together these points say where somebody spends their time.
    UPDATE sessions SET
        location            = NULL,
        location_accuracy_m = NULL,
        location_at         = NULL
    WHERE user_id = target;

    -- Where each bench photo was taken (V35): the fundi's bench, which is their workshop.
    UPDATE bench_photos SET
        location            = NULL,
        location_accuracy_m = NULL,
        location_at         = NULL
    WHERE user_id = target;

    -- What the maker called each piece. Often the customer's name.
    UPDATE pieces SET
        label = NULL
    WHERE user_id = target;

    -- The roster. A nickname identifies a person, and so does a number (V30); the links
    -- to parts stay, nameless. Employee or temporary says nothing about who, and stays.
    UPDATE workers SET
        name  = NULL,
        phone = NULL
    WHERE user_id = target;

    -- The studios this account said it worked at (V31): each names a workshop and its
    -- owner's number. The rows stay, so the link record below keeps its ids.
    UPDATE worker_studios SET
        name  = NULL,
        phone = NULL
    WHERE user_id = target;

    -- The reports this account sent (V32): the names it printed, and the snapshot of what
    -- it said, which holds those names and verdict text. The rows stay, with their hashes.
    UPDATE reports SET
        defect_snapshot = '{}'::jsonb,
        printed_names   = NULL
    WHERE user_id = target;

    -- The detail answers on this account's assessments (V37): Claude's words about the
    -- fundi's pieces, and the improvement's title. The rows stay, with their times, buttons
    -- and usage.
    UPDATE fundi_detail_answers SET
        finding_title = NULL,
        answer_text   = NULL
    WHERE session_id IN (SELECT s.id FROM sessions s WHERE s.user_id = target);

    -- The translations of this account's assessments' replies (V41): Claude's words about
    -- the fundi's pieces, in the other language. The rows stay, with their language, times
    -- and usage.
    UPDATE message_translations SET
        translated_text = NULL
    WHERE session_id IN (SELECT s.id FROM sessions s WHERE s.user_id = target);

    -- The notes on the AI reply reports this account sent (V48): free text a person typed,
    -- which may name somebody. The rows stay, with their reason, language, reply and time.
    UPDATE ai_reply_reports SET
        note = NULL
    WHERE user_id = target;

    -- Each photo's camera metadata: GPS, serial numbers, owner and artist names.
    UPDATE attachments SET
        photo_meta = NULL
    WHERE photo_meta IS NOT NULL
      AND message_id IN (
          SELECT m.id FROM messages m JOIN sessions s ON s.id = m.session_id
           WHERE s.user_id = target
      );

    -- The fundi's M-Pesa transactions and unread counts (V29), whole: the comments can
    -- name people, and the rest is the fundi's own finances.
    DELETE FROM mpesa_transactions WHERE user_id = target;
    DELETE FROM mpesa_unread_counts WHERE user_id = target;

    -- The same for PesaLog's (V33). tracker_deletions stays: it holds counts and times.
    DELETE FROM tracker_transactions WHERE user_id = target;
    DELETE FROM tracker_unread_counts WHERE user_id = target;

    -- Every device signed out. Otherwise a phone holding a live refresh token keeps
    -- working against an account that no longer has an owner.
    DELETE FROM refresh_tokens WHERE user_id = target;

    -- The numbers above being gone ends every link this account was on, on either side.
    -- Recorded now, so the record says when.
    PERFORM sync_worker_link_events();

    -- The Kagua shop account this Fundi Bora account signs in to (V43, row 53), deleted the
    -- same way and with it: its tablets are signed out, and its assessments stay. A shop
    -- account links to nothing of its own, so this goes one level deep.
    PERFORM anonymise_user(u.id) FROM users u WHERE u.shop_of_user_id = target AND u.anonymised_at IS NULL;

    RETURN affected > 0;
END;
$$;

-- Self-test of the deletion, after the definition: INSERTs only, never an UPDATE or a DELETE,
-- for the reason the first block gives. Deleting an account clears the note on its report and
-- keeps the report, its reason and its language; another account's note is left alone.
DO $$
DECLARE
    deleted_user uuid := '00000000-0000-4000-8000-000000000487';
    bystander    uuid := '00000000-0000-4000-8000-000000000488';
    session_a    uuid := '00000000-0000-4000-8000-000000000489';
    session_b    uuid := '00000000-0000-4000-8000-00000000048a';
    reply_a      uuid := '00000000-0000-4000-8000-00000000048b';
    reply_b      uuid := '00000000-0000-4000-8000-00000000048c';
    report_a     uuid := '00000000-0000-4000-8000-00000000048d';
    report_b     uuid := '00000000-0000-4000-8000-00000000048e';
BEGIN
    BEGIN
        INSERT INTO users (id, audience, phone, password_hash) VALUES (deleted_user, 'buyer', '+999000000487', 'self-test');
        INSERT INTO users (id, audience, phone, password_hash) VALUES (bystander, 'buyer', '+999000000488', 'self-test');
        INSERT INTO sessions (id, user_id, item_type_id, audience)
        VALUES (session_a, deleted_user, 'wooden-table', 'buyer'), (session_b, bystander, 'wooden-table', 'buyer');
        INSERT INTO messages (id, session_id, role, text, ordinal)
        VALUES (reply_a, session_a, 'ASSISTANT', 'self-test reply', 0), (reply_b, session_b, 'ASSISTANT', 'self-test reply', 0);
        INSERT INTO ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
        VALUES (report_a, deleted_user, session_a, reply_a, 'buyer', 'offensive', 'sw', 'names somebody'),
               (report_b, bystander, session_b, reply_b, 'buyer', 'wrong', 'en', 'kept');

        IF NOT anonymise_user(deleted_user) THEN
            RAISE EXCEPTION 'V48 self-test: anonymise_user did not anonymise the account';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_a AND note IS NULL
                        AND reason = 'offensive' AND shown_language = 'sw' AND message_id = reply_a
                        AND user_id = deleted_user) THEN
            RAISE EXCEPTION 'V48 self-test: deletion did not clear the note, or lost the report';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM ai_reply_reports WHERE id = report_b AND note = 'kept') THEN
            RAISE EXCEPTION 'V48 self-test: deletion cleared another account''s note';
        END IF;

        RAISE EXCEPTION 'V48 deletion self-test passed' USING ERRCODE = 'P0V48';
    EXCEPTION WHEN SQLSTATE 'P0V48' THEN
        NULL;
    END;
END
$$;

INSERT INTO schema_migrations (version) VALUES ('V48__ai_reply_reports')
    ON CONFLICT (version) DO NOTHING;

COMMIT;
