#!/bin/bash
# Repeats, after a restore from a backup, every deletion the backup does not hold (release
# scope row 93). A restore of a disk snapshot or a pre-deploy dump brings back each account
# deleted after the backup was made, and each person's ExpenseLog records deleted after it.
# This script reads the record of deletions kept off the server and deletes them again, by the
# same database functions the server uses: anonymise_user for each account, and
# delete_tracker_records (V47) for each ExpenseLog deletion made at or after the backup.
#
#   bash tools/reapply-deletions.sh <record.csv> <backup time>
#   bash tools/reapply-deletions.sh deletions.csv 2026-12-16T06:00:00Z
#
# The record is a CSV with the header `account_id,app,deleted_at`, one deletion per line:
#   account_id  the account's internal id, as /api/v1/account-deletions gives it;
#   app         kagua or fundi_bora for a deleted account (the value that route gives), or
#               expenselog_records for a deletion of ExpenseLog records alone;
#   deleted_at  when, as ISO-8601 in UTC: 2026-12-16T09:30:00Z, with or without a fraction of
#               a second.
# The backup time is when the restored backup was made, in UTC, in the same form. Take it from
# the deploy's own message for a pre-deploy dump, or from AWS for a snapshot; never from the
# dump's file name, which is the deploying Mac's local time. Every account on the record is
# deleted again (anonymise_user answers false for one already deleted, and changes nothing). An
# ExpenseLog deletion is repeated when it was made in the same second as the backup or later:
# repeating one the backup already holds removes nothing and records a zero.
#
# Run it after the restore and before the service starts again, as docs/phase-2-backend.md,
# "Restoring from a backup", says. It refuses unless kagua is stopped, so nothing is written
# between the restore and the deletions. It shows the SQL it will run and asks before sending
# one SSM command, which runs that SQL as postgres in one transaction, and refuses there,
# before running anything, if the restored database predates V47. Needs the AWS CLI signed in
# (aws sso login --profile uchicago), the Session Manager plugin, and jq. The instance is the
# one below; a restore onto another instance means changing it first.
#
# A line that fails any check stops the whole file before anything is sent: an id is used in
# SQL only after it matches the shape of a uuid exactly.
set -euo pipefail

PROFILE="${AWS_PROFILE:-uchicago}"
REGION=us-east-1
INSTANCE=i-06c19c68c05b8a0df

UUID_SHAPE='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
TIME_SHAPE='^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$'

usage() { echo "usage: bash tools/reapply-deletions.sh <record.csv> <backup time, e.g. 2026-12-16T06:00:00Z>" >&2; exit 2; }
[ $# -eq 2 ] || usage
RECORD=$1
BACKUP=$2
[ -r "$RECORD" ] || { echo "reapply: cannot read $RECORD" >&2; exit 1; }
[[ "$BACKUP" =~ $TIME_SHAPE ]] || { echo "reapply: the backup time '$BACKUP' is not like 2026-12-16T06:00:00Z" >&2; exit 1; }

# To the second, so two times compare as text: "06:00:00.700Z" sorts before "06:00:00Z".
to_second() { local t=${1%Z}; echo "${t%%.*}Z"; }
BACKUP_S=$(to_second "$BACKUP")

# ------------------------------------------------------------------ read and check the record

ACCOUNTS=""
EXPENSELOG=""
accounts=0
expenselog=0
skipped=0
line_no=0
problems=0
while IFS= read -r line || [ -n "$line" ]; do
    line_no=$((line_no + 1))
    line=${line%$'\r'}
    if [ "$line_no" -eq 1 ]; then
        [ "$line" = "account_id,app,deleted_at" ] || {
            echo "reapply: line 1 must be the header account_id,app,deleted_at, not '$line'" >&2
            problems=$((problems + 1))
        }
        continue
    fi
    [ -n "$line" ] || continue
    IFS=, read -r id app at extra <<<"$line"
    if [ -n "${extra:-}" ] || ! [[ "$id" =~ $UUID_SHAPE ]] || ! [[ "$at" =~ $TIME_SHAPE ]]; then
        echo "reapply: line $line_no is not an id, an app and a UTC time: '$line'" >&2
        problems=$((problems + 1))
        continue
    fi
    case "$app" in
        kagua|fundi_bora)
            ACCOUNTS="$ACCOUNTS $id"
            accounts=$((accounts + 1)) ;;
        expenselog_records)
            if [[ "$(to_second "$at")" < "$BACKUP_S" ]]; then
                skipped=$((skipped + 1))
            else
                EXPENSELOG="$EXPENSELOG $id"
                expenselog=$((expenselog + 1))
            fi ;;
        *)
            echo "reapply: line $line_no names the app '$app', not kagua, fundi_bora or expenselog_records" >&2
            problems=$((problems + 1)) ;;
    esac
done <"$RECORD"
[ "$line_no" -ge 1 ] || { echo "reapply: $RECORD is empty" >&2; exit 1; }
if [ "$problems" -gt 0 ]; then
    echo "reapply: $problems line(s) refused; nothing was sent. Correct the record and run it again." >&2
    exit 1
fi
if [ "$accounts" -eq 0 ] && [ "$expenselog" -eq 0 ]; then
    echo "Nothing to repeat: no account on the record, and no ExpenseLog deletion since $BACKUP."
    exit 0
fi

# ------------------------------------------------------------------ the SQL

# Each id has matched UUID_SHAPE, so it can stand in an array literal. Each statement acts only
# on accounts the restored database holds: one created after the backup is not there to delete.
# An ExpenseLog deletion is repeated for a Fundi Bora account only, the only kind ExpenseLog
# signs in with, and records the account's own audience, as the server does.
uuid_array() { local out="" id; for id in "$@"; do out="${out:+$out,}$id"; done; echo "'{$out}'::uuid[]"; }
SQL_FILE=$(mktemp)
trap 'rm -f "$SQL_FILE"' EXIT
{
    echo "BEGIN;"
    echo "SET lock_timeout = '5s';"
    # shellcheck disable=SC2086
    [ "$expenselog" -eq 0 ] || echo "SELECT u.id AS expenselog_records, d.* FROM users u, delete_tracker_records(u.id, u.audience, NULL) d WHERE u.id = ANY($(uuid_array $EXPENSELOG)) AND u.audience = 'fundi';"
    # shellcheck disable=SC2086
    [ "$accounts" -eq 0 ] || echo "SELECT u.id AS account, anonymise_user(u.id) AS anonymised FROM users u WHERE u.id = ANY($(uuid_array $ACCOUNTS));"
    echo "COMMIT;"
} >"$SQL_FILE"

SQL_B64=$(base64 <"$SQL_FILE" | tr -d '\n')
[ "${#SQL_B64}" -lt 50000 ] || {
    echo "reapply: the SQL is too large for one SSM command (${#SQL_B64} bytes in base64); nothing was sent" >&2
    exit 1
}

echo "Record: $RECORD. Backup made at $BACKUP."
echo "  accounts to delete again: $accounts"
echo "  ExpenseLog deletions since the backup: $expenselog (before it, left alone: $skipped)"
echo
cat "$SQL_FILE"
echo
read -r -p "Send this to the server, to run as postgres in one transaction? [y/N] " answer </dev/tty
[ "$answer" = y ] || { echo "Nothing was sent."; exit 0; }

# ------------------------------------------------------------------ one SSM command

# Runs on the box, whose shell is sh. Refuses unless kagua is stopped: "activating", between
# restarts of a failing jar, is not stopped. Refuses, before the transaction, on a database
# restored from before V47. psql -X: no .psqlrc runs anything but the file shown above.
# Written by a function rather than inside $( … ): bash 3.2, the Mac's, ends a command
# substitution at the first unmatched ")" of a case pattern, even in a here-document. The
# patterns carry their opening bracket too, which sh accepts.
remote_script() {
    cat <<SH
set -e
state=\$(systemctl is-active kagua || true)
case "\$state" in
    (inactive|failed) ;;
    (*) echo "kagua is \$state. Stop it (systemctl stop kagua) before repeating deletions, then run this again." >&2; exit 1 ;;
esac
if [ "$expenselog" -gt 0 ]; then
    present=\$(sudo -u postgres psql -X -d kagua -Atc "select to_regprocedure('delete_tracker_records(uuid,text,integer)') is not null")
    if [ "\$present" != t ]; then
        echo "The restored database predates V47. Apply the pending migrations first (bash /opt/kagua/db/apply.sh), then run this again." >&2
        exit 1
    fi
fi
f=\$(mktemp)
trap 'rm -f "\$f"' EXIT
echo '$SQL_B64' | base64 -d > "\$f"
chmod 0644 "\$f"
sudo -u postgres psql -X -d kagua -v ON_ERROR_STOP=1 -A -F ' ' -f "\$f"
echo "Deletions repeated. Start the service: systemctl start kagua"
SH
}
SCRIPT=$(remote_script)
params=$(jq -n --arg script "$SCRIPT" '{commands: [$script]}')
command_id=$(aws ssm send-command --profile "$PROFILE" --region "$REGION" \
    --instance-ids "$INSTANCE" --document-name AWS-RunShellScript \
    --comment "reapply deletions after a restore to $BACKUP" --parameters "$params" \
    --query Command.CommandId --output text)
[ -n "$command_id" ] || { echo "reapply: could not send the command" >&2; exit 1; }
status=Pending
for _ in $(seq 1 100); do
    if out=$(aws ssm get-command-invocation --profile "$PROFILE" --region "$REGION" \
        --command-id "$command_id" --instance-id "$INSTANCE" --query Status --output text 2>&1); then
        status=$out
    else
        # Only "not registered yet" is worth waiting through, as in the deploy script.
        case "$out" in *InvocationDoesNotExist*) ;; *) echo "reapply: $out" >&2; exit 1 ;; esac
    fi
    case "$status" in Pending|InProgress|Delayed) sleep 3 ;; *) break ;; esac
done
aws ssm get-command-invocation --profile "$PROFILE" --region "$REGION" \
    --command-id "$command_id" --instance-id "$INSTANCE" \
    --query '{o: StandardOutputContent, e: StandardErrorContent}' --output json |
    jq -r '.o, .e'
if [ "$status" != Success ]; then
    echo "reapply: the command ended $status on the server (command $command_id)" >&2
    case "$status" in Pending|InProgress|Delayed)
        echo "  It may still be running there and may yet commit; check before running this again." >&2 ;;
    esac
    exit 1
fi
