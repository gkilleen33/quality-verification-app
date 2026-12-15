#!/bin/bash
# Repeats, after a restore from a backup, every deletion the backup does not hold (release
# scope row 93). A restore of a disk snapshot or a pre-deploy dump brings back each account
# deleted after the backup was made, and each person's ExpenseLog records deleted after it.
# This script reads the record of deletions kept off the server and deletes them again, by the
# same database functions the server uses: anonymise_user for each account, and
# delete_tracker_records (V47) for each ExpenseLog deletion made after the backup.
#
#   bash tools/reapply-deletions.sh <record.csv> <backup time>
#   bash tools/reapply-deletions.sh deletions.csv 2026-12-16T06:00:00Z
#
# The record is a CSV with the header `account_id,app,deleted_at`, one deletion per line:
#   account_id  the account's internal id, as /api/v1/account-deletions gives it;
#   app         kagua or fundi_bora for a deleted account (the value that route gives), or
#               expenselog_records for a deletion of ExpenseLog records alone;
#   deleted_at  when, as ISO-8601 in UTC: 2026-12-16T09:30:00Z.
# The backup time is when the restored backup was made, in the same form. Every account on the
# record is deleted again (anonymise_user answers false for one already deleted, and changes
# nothing); an ExpenseLog deletion is repeated only if it was made after the backup.
#
# Run it after the restore and before the service starts again, as the restore steps in
# docs/phase-2-backend.md say: it refuses while kagua is running, so nothing is written
# between the restore and the deletions. It shows the SQL it will run and asks before sending
# one SSM command, which runs that SQL as postgres in one transaction. Needs the AWS CLI signed
# in (aws sso login --profile uchicago), the Session Manager plugin, and jq.
#
# A line that fails any check stops the whole file before anything is sent: an id is used in
# SQL only after it matches the shape of a uuid exactly.
set -euo pipefail

PROFILE="${AWS_PROFILE:-uchicago}"
REGION=us-east-1
INSTANCE=i-06c19c68c05b8a0df

UUID_SHAPE='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
TIME_SHAPE='^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$'

usage() { echo "usage: bash tools/reapply-deletions.sh <record.csv> <backup time, e.g. 2026-12-16T06:00:00Z>" >&2; exit 2; }
[ $# -eq 2 ] || usage
RECORD=$1
BACKUP=$2
[ -r "$RECORD" ] || { echo "reapply: cannot read $RECORD" >&2; exit 1; }
[[ "$BACKUP" =~ $TIME_SHAPE ]] || { echo "reapply: the backup time '$BACKUP' is not like 2026-12-16T06:00:00Z" >&2; exit 1; }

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
            # Same form on both sides, so the text comparison is the time comparison.
            if [[ "$at" > "$BACKUP" ]]; then
                EXPENSELOG="$EXPENSELOG $id"
                expenselog=$((expenselog + 1))
            else
                skipped=$((skipped + 1))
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
    echo "Nothing to repeat: no account on the record, and no ExpenseLog deletion after $BACKUP."
    exit 0
fi

# ------------------------------------------------------------------ the SQL

# Each id has matched UUID_SHAPE, so it can stand in a literal. Each call runs only for an
# account the restored database holds: one created after the backup is not there to delete, and
# delete_tracker_records would otherwise record a deletion for an account that does not exist.
SQL_FILE=$(mktemp)
trap 'rm -f "$SQL_FILE"' EXIT
{
    echo "BEGIN;"
    echo "SET lock_timeout = '5s';"
    for id in $EXPENSELOG; do
        echo "SELECT '$id' AS expenselog_records, d.* FROM users u, delete_tracker_records(u.id, 'fundi', NULL) d WHERE u.id = '$id'::uuid;"
    done
    for id in $ACCOUNTS; do
        echo "SELECT '$id' AS account, anonymise_user(u.id) AS anonymised FROM users u WHERE u.id = '$id'::uuid;"
    done
    echo "COMMIT;"
} >"$SQL_FILE"

echo "Record: $RECORD. Backup made at $BACKUP."
echo "  accounts to delete again: $accounts"
echo "  ExpenseLog deletions after the backup: $expenselog (before it, left alone: $skipped)"
echo
cat "$SQL_FILE"
echo
read -r -p "Send this to the server, to run as postgres in one transaction? [y/N] " answer </dev/tty
[ "$answer" = y ] || { echo "Nothing was sent."; exit 0; }

# ------------------------------------------------------------------ one SSM command

SQL_B64=$(base64 <"$SQL_FILE" | tr -d '\n')
[ "${#SQL_B64}" -lt 50000 ] || { echo "reapply: the SQL is too large for one command; split the record" >&2; exit 1; }
SCRIPT=$(cat <<SH
set -e
if systemctl is-active --quiet kagua; then
    echo "kagua is running. Stop it (systemctl stop kagua) before repeating deletions, then run this again." >&2
    exit 1
fi
f=\$(mktemp)
echo '$SQL_B64' | base64 -d > "\$f"
chmod 0644 "\$f"
sudo -u postgres psql -d kagua -v ON_ERROR_STOP=1 -A -F ' ' -f "\$f"
rm -f "\$f"
echo "Deletions repeated. Start the service: systemctl start kagua"
SH
)
params=$(jq -n --arg script "$SCRIPT" '{commands: [$script]}')
command_id=$(aws ssm send-command --profile "$PROFILE" --region "$REGION" \
    --instance-ids "$INSTANCE" --document-name AWS-RunShellScript \
    --comment "reapply deletions after a restore to $BACKUP" --parameters "$params" \
    --query Command.CommandId --output text)
[ -n "$command_id" ] || { echo "reapply: could not send the command" >&2; exit 1; }
status=Pending
for _ in $(seq 1 100); do
    status=$(aws ssm get-command-invocation --profile "$PROFILE" --region "$REGION" \
        --command-id "$command_id" --instance-id "$INSTANCE" --query Status --output text 2>/dev/null || echo Pending)
    case "$status" in Pending|InProgress|Delayed) sleep 3 ;; *) break ;; esac
done
aws ssm get-command-invocation --profile "$PROFILE" --region "$REGION" \
    --command-id "$command_id" --instance-id "$INSTANCE" \
    --query '{o: StandardOutputContent, e: StandardErrorContent}' --output json |
    jq -r '.o, .e'
[ "$status" = Success ] || { echo "reapply: the command ended $status on the server (command $command_id)" >&2; exit 1; }
