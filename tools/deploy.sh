#!/bin/bash
# Deploys a release to the server in one command: finds the migrations the server has not
# applied, uploads them and the release's jar, rehearses the migrations against the live
# database in a transaction that rolls back, asks, snapshots the database and the running
# jar, applies the migrations, sets each app's latest version and marks the prompt cache
# out of date, installs the jar it uploaded, and checks the result. After the check it
# installs the daily removal of pre-deploy dumps older than 2 days (kagua-prune-dumps.timer,
# release scope row 92), from the release's own unit files. It ends with a read-only package
# security check, which reports and changes nothing.
#
# The latest versions come from the release's build.gradle.kts files (tools/app-versions.sh),
# so phones on an older release are told to update without anyone editing the server by
# hand; the minimums stay as the server has them, and the deploy stops before asking if the
# server serves a minimum other than the one it would keep. The prompt cache is marked out of
# date because the server keeps each prompt on disk for 24 hours and a restart does not
# refresh it, so a prompt merged just after a fetch would otherwise reach phones a day after
# the deploy.
#
#   tools/deploy.sh            # the nightly release (main at its last merge)
#   tools/deploy.sh v0.2.0     # a tagged release; prefer these once they exist
#
# Needs the AWS CLI signed in (aws sso login --profile uchicago), the Session Manager
# plugin, gh, jq, and curl. Every remote step is one SSM command run as root on the box,
# whose shell is sh, not bash. Nothing changes on the server before the yes, except a
# staging folder in /tmp; after it, the script stops at the first failure and says what
# was done and how to recover.
#
# Why one script: the order matters and is easy to get wrong by hand. Migrations go before
# the jar, because new code expects new tables; the jar goes straight after, because some
# migrations (V21) leave the old code answering wrongly until it is replaced; the rehearsal
# has to see every pending migration in one transaction, since each builds on the last;
# and the jar is uploaded before the yes and checked against the release, so the one
# installed is the one rehearsed beside, not whatever the tag points at by then.
set -euo pipefail

RELEASE="${1:-nightly}"
PROFILE="${AWS_PROFILE:-uchicago}"
REGION=us-east-1
INSTANCE=i-06c19c68c05b8a0df
REPO=gkilleen33/quality-verification-app
RUN_ID=$(date +%Y%m%d-%H%M%S)
STAGE=/tmp/kagua-deploy-$RUN_ID
BACKUPS=/var/backups/kagua
# Where systemd reads each app's latest and minimum versionCode (the drop-in in
# server/deploy/systemd/kagua.service.d/), and where the server keeps the prompts it fetched
# (Application.kt: KAGUA_DATA_DIR, /var/lib/kagua, plus "prompts").
APP_VERSIONS_CONF=/etc/systemd/system/kagua.service.d/app-versions.conf
PROMPT_CACHE=/var/lib/kagua/prompts
ROOT=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
LOCAL_TMP=$(mktemp -d)
DONE="nothing on the server"

# The release name is interpolated into scripts that run as root on the box.
[[ "$RELEASE" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "deploy: '$RELEASE' is not a release name" >&2; exit 1; }

# On any exit before the end, say how far it got and what to do next.
finish() {
    local code=$?
    rm -rf "$LOCAL_TMP"
    [ "$code" -eq 0 ] && return
    echo >&2
    echo "deploy: stopped. Completed: $DONE." >&2
    case "$DONE" in
        *", checked")
            # Only a step after the check was stopped (the dump removal timer, or the package
            # check): the release is installed and answered its health check.
            echo "  The deploy itself finished and passed its check; only a later step was stopped." >&2
            echo "  The next deploy installs the dump removal timer again." >&2 ;;
        *"install started"*)
            echo "  The install step started: the app versions file may be replaced, the prompt cache" >&2
            echo "  marked out of date, and the jar replaced." >&2
            echo "  Re-run the install:   tools/deploy.sh $RELEASE   (nothing pending, so it goes straight to the jar)" >&2
            echo "  Or go back:           restore $BACKUPS/kagua-pre-deploy-$RUN_ID.jar and, if it exists," >&2
            echo "                        $BACKUPS/app-versions-pre-deploy-$RUN_ID.conf (then daemon-reload)" >&2
            case "$DONE" in *"migrations applied"*)
                echo "                        and the database from $BACKUPS/pre-deploy-$RUN_ID.dump" >&2 ;;
            esac ;;
        *"migrations applied"*)
            echo "  The new schema is live and the old jar may still be running." >&2
            echo "  Re-run the install:   tools/deploy.sh $RELEASE   (nothing pending, so it goes straight to the jar)" >&2
            echo "  Or go back:           restore $BACKUPS/pre-deploy-$RUN_ID.dump and $BACKUPS/kagua-pre-deploy-$RUN_ID.jar" >&2 ;;
        *"snapshot taken"*)
            echo "  Nothing was applied. The snapshot is $BACKUPS/pre-deploy-$RUN_ID.dump." >&2 ;;
    esac
    # Row 92: the dump named above does not wait for a restore planned for next week.
    case "$DONE" in
        *", checked") ;;
        *"snapshot taken"*)
            echo "  Where kagua-prune-dumps.timer is installed, it deletes that dump 2 to 3 days from now." >&2 ;;
    esac
    # Row 93: a database restored from the dump has lost every deletion made since it was taken.
    # The dump's file name is this Mac's local time; the reapply step needs UTC, taken just
    # before the dump began, which errs towards repeating a deletion rather than missing one.
    case "$DONE" in
        *", checked") ;;
        *"migrations applied"*)
            echo "  If you restore the database, first export the record of deletions from it" >&2
            echo "  (docs/phase-2-backend.md, \"Restoring from a backup\", step 0), then systemctl stop kagua," >&2
            echo "  restore, bash tools/reapply-deletions.sh <record.csv> ${DUMP_UTC:-<dump time in UTC>}," >&2
            echo "  and systemctl start kagua." >&2 ;;
    esac
}
trap finish EXIT

# Runs stdin as a shell script on the box and prints its output. $1 names the step in the
# SSM history. Exits the whole deploy if the step fails.
remote() {
    local step=$1 params id status out err
    params=$(jq -n --arg script "$(cat)" '{commands: [$script]}')
    id=$(aws ssm send-command --profile "$PROFILE" --region "$REGION" \
        --instance-ids "$INSTANCE" --document-name AWS-RunShellScript \
        --comment "deploy $RUN_ID: $step" --parameters "$params" \
        --query Command.CommandId --output text) || exit 1
    # Inside $(...) bash 3.2 does not stop on errors, so a failed send must stop here.
    [ -n "$id" ] || { echo "deploy: could not send '$step' to the server" >&2; exit 1; }
    status=Pending
    # Up to 15 minutes; a waiter would give up after 100 seconds.
    for _ in $(seq 1 300); do
        if out=$(aws ssm get-command-invocation --profile "$PROFILE" --region "$REGION" \
            --command-id "$id" --instance-id "$INSTANCE" --query Status --output text 2>&1); then
            status=$out
        else
            # Only "not registered yet" is worth waiting through.
            case "$out" in *InvocationDoesNotExist*) ;; *) echo "deploy: $out" >&2; exit 1 ;; esac
        fi
        case "$status" in Pending|InProgress|Delayed) sleep 3 ;; *) break ;; esac
    done
    out=$(aws ssm get-command-invocation --profile "$PROFILE" --region "$REGION" \
        --command-id "$id" --instance-id "$INSTANCE" \
        --query '{o: StandardOutputContent, e: StandardErrorContent}' --output json) || exit 1
    jq -r '.o | rtrimstr("\n")' <<<"$out"
    err=$(jq -r '.e' <<<"$out")
    [ -z "$err" ] || echo "$err" >&2
    if [ "$status" != Success ]; then
        echo "deploy: '$step' ended $status on the server (command $id)" >&2
        case "$status" in Pending|InProgress|Delayed)
            echo "  It may still be running there; check before retrying." >&2 ;;
        esac
        exit 1
    fi
}

echo "== preflight"
aws sts get-caller-identity --profile "$PROFILE" --query Arn --output text >/dev/null 2>&1 || {
    echo "deploy: not signed in to AWS; run: aws sso login --profile $PROFILE" >&2
    exit 1
}
git -C "$ROOT" fetch -q --force origin main "+refs/tags/*:refs/tags/*"
SHA=$(git -C "$ROOT" rev-parse "refs/tags/$RELEASE^{commit}")
MAIN=$(git -C "$ROOT" rev-parse origin/main)
# nightly is rebuilt by CI a few minutes after each merge. Deploying it before then would
# install the previous merge's jar beside this merge's migrations.
if [ "$RELEASE" = nightly ] && [ "$SHA" != "$MAIN" ]; then
    echo "deploy: nightly is at ${SHA:0:7} but main is at ${MAIN:0:7}; wait for CI to publish" >&2
    exit 1
fi
JAR_URL="https://github.com/$REPO/releases/download/$RELEASE/kagua-server.jar"
curl -fsSL --retry 3 -o "$LOCAL_TMP/kagua.jar" "$JAR_URL" || {
    echo "deploy: release $RELEASE has no kagua-server.jar" >&2
    exit 1
}
JAR_SUM=$(shasum -a 256 "$LOCAL_TMP/kagua.jar" | cut -d' ' -f1)
echo "release $RELEASE = ${SHA:0:7}, jar ${JAR_SUM:0:12}"

LOCAL=$(git -C "$ROOT" ls-tree --name-only "$SHA" server/db/migrations/ |
    sed 's|.*/||' | grep -E '^V[0-9]+__.*\.sql$' | sort -V)
for f in $LOCAL; do
    [[ "$f" =~ ^V[0-9]+__[a-z0-9_]+\.sql$ ]] || { echo "deploy: unexpected migration name $f" >&2; exit 1; }
done
APPLIED=$(remote "list applied migrations" <<'SH'
sudo -u postgres psql -d kagua -Atc 'select version from schema_migrations'
SH
)
[ -n "$APPLIED" ] || { echo "deploy: the server reported no applied migrations; stopping" >&2; exit 1; }
PENDING=""
for f in $LOCAL; do
    grep -qxF "${f%.sql}" <<<"$APPLIED" || PENDING="$PENDING $f"
done
for v in $APPLIED; do
    grep -qxF "$v.sql" <<<"$LOCAL" || {
        echo "deploy: the server has applied $v, which $RELEASE does not contain; stopping" >&2
        exit 1
    }
done
echo "pending migrations:${PENDING:- none}"

# The app versions the release sets. The installed file is read, not changed, here: its
# minimums and download links are carried over, and only the latest versions move.
remote "read app versions" > "$LOCAL_TMP/installed-app-versions.conf" <<SH
cat $APP_VERSIONS_CONF 2>/dev/null || true
SH
bash "$ROOT/tools/app-versions.sh" "$ROOT" "$SHA" "$LOCAL_TMP/installed-app-versions.conf" \
    > "$LOCAL_TMP/app-versions.conf"
# The value of one setting in the new file, and what the server will report for it: the
# server raises latest to the minimum when the minimum is higher (AppVersions.kt).
new_setting() { sed -n "s/^Environment=\"$1=\\(.*\\)\"\$/\\1/p" "$LOCAL_TMP/app-versions.conf" | tail -n 1; }
reported_latest() {
    local latest minimum
    latest=$(new_setting "KAGUA_APP_LATEST_$1")
    minimum=$(new_setting "KAGUA_APP_MINIMUM_$1")
    [ "$minimum" -gt "$latest" ] && echo "$minimum" || echo "$latest"
}
LATEST_KAGUA=$(reported_latest KAGUA)
LATEST_FUNDI=$(reported_latest FUNDI)
LATEST_TRACKER=$(reported_latest TRACKER)
MINIMUM_KAGUA=$(new_setting KAGUA_APP_MINIMUM_KAGUA)
MINIMUM_FUNDI=$(new_setting KAGUA_APP_MINIMUM_FUNDI)
MINIMUM_TRACKER=$(new_setting KAGUA_APP_MINIMUM_TRACKER)
echo "app versions: latest Kagua $LATEST_KAGUA, Fundi Bora $LATEST_FUNDI, PesaLog $LATEST_TRACKER;" \
    "minimum Kagua $MINIMUM_KAGUA, Fundi Bora $MINIMUM_FUNDI, PesaLog $MINIMUM_TRACKER (kept as installed)"
# The minimums the running server serves now must be the ones the new file keeps. A
# difference means the installed file says something the script did not read, or was edited
# without a restart; either way a deploy could unblock phones a minimum was blocking, so it
# stops here, before anything changes, and the file is put right by hand first.
remote "read served app versions" > "$LOCAL_TMP/served.txt" <<'SH'
for app in kagua fundi tracker; do
    printf '%s ' "$app"
    curl -fsS --max-time 5 "http://127.0.0.1:8080/v1/auth/config?app=$app" || printf 'unreadable'
    echo
done
SH
for pair in kagua:$MINIMUM_KAGUA fundi:$MINIMUM_FUNDI tracker:$MINIMUM_TRACKER; do
    app=${pair%%:*}
    keep=${pair#*:}
    served=$(sed -n "s/^$app .*\"minimum\":\\([0-9][0-9]*\\)[,}].*/\\1/p" "$LOCAL_TMP/served.txt")
    if [ -z "$served" ]; then
        echo "deploy: could not read the minimum the server serves for $app; carrying on with $keep from the installed file" >&2
    elif [ "$served" != "$keep" ]; then
        echo "deploy: the server serves minimum $served for $app, but the installed $APP_VERSIONS_CONF reads as $keep;" >&2
        echo "  put the file right on the server (daemon-reload and restart kagua), then deploy again" >&2
        exit 1
    fi
done

# The rehearsal strips each file's own BEGIN; and COMMIT; to run them all in one
# transaction. A transaction line written any other way would survive the strip and
# commit for real before the prompt, so each file must have exactly one of each, and no
# other line that ends a transaction.
for f in $PENDING; do
    body=$(git -C "$ROOT" show "$SHA:server/db/migrations/$f")
    case "$body" in *$'\r'*) echo "deploy: $f has Windows line endings" >&2; exit 1 ;; esac
    [ "$(grep -cx 'BEGIN;' <<<"$body")" = 1 ] && [ "$(grep -cx 'COMMIT;' <<<"$body")" = 1 ] || {
        echo "deploy: $f must have exactly one 'BEGIN;' line and one 'COMMIT;' line" >&2; exit 1
    }
    if grep -v -x -e 'BEGIN;' -e 'COMMIT;' <<<"$body" | grep -qiE '^[[:space:]]*(commit|rollback|end)[[:space:]]*(transaction|work)?[[:space:]]*;[[:space:]]*(--.*)?$'; then
        # PL/pgSQL bodies end blocks with END; on its own line, which is not a transaction
        # end; allow those only inside $$ ... $$.
        if awk '/\$\$/{n++} n%2==0 && tolower($0) ~ /^[[:space:]]*(commit|rollback|end)[[:space:]]*(transaction|work)?[[:space:]]*;/{bad=1} END{exit !bad}' <<<"$(grep -v -x -e 'BEGIN;' -e 'COMMIT;' <<<"$body")"; then
            echo "deploy: $f ends a transaction outside its final COMMIT;" >&2; exit 1
        fi
    fi
done

echo "== upload"
# SSM refuses a command document much over 64 KB, so each migration travels in a command
# of its own: v0.5.0's six came to 121 KB in base64 together, and none is over 30 KB. They
# land in the staging folder, and the checksums below are taken once all have arrived, so
# a file that went missing or was cut short stops the deploy as before.
for f in $PENDING; do
    B64=$(git -C "$ROOT" show "$SHA:server/db/migrations/$f" | base64 | tr -d '\n')
    [ "${#B64}" -lt 50000 ] || { echo "deploy: $f is too large to send in one command (${#B64} bytes in base64)" >&2; exit 1; }
    echo "set -e; mkdir -p $STAGE; echo '$B64' | base64 -d > $STAGE/$f" | remote "upload $f" >/dev/null
    echo "sent $f"
done
VERSIONS_B64=$(base64 < "$LOCAL_TMP/app-versions.conf" | tr -d '\n')
{
    echo "set -e; mkdir -p $STAGE"
    echo "echo '$VERSIONS_B64' | base64 -d > $STAGE/app-versions.conf"
    echo "curl -fsSL --retry 3 -o $STAGE/kagua.jar '$JAR_URL'"
    echo "cd $STAGE && sha256sum kagua.jar app-versions.conf$PENDING"
    # Anything in the migrations folder that is neither applied nor pending would be
    # applied by apply.sh too.
    echo "ls /opt/kagua/db/migrations | sed 's/^/present: /'"
} | remote "upload" > "$LOCAL_TMP/upload.txt"
grep -q "^$JAR_SUM  kagua.jar$" "$LOCAL_TMP/upload.txt" || {
    echo "deploy: the jar the server downloaded differs from the release's (was it rebuilt?); stopping" >&2
    exit 1
}
want=$(shasum -a 256 < "$LOCAL_TMP/app-versions.conf" | cut -d' ' -f1)
grep -q "^$want  app-versions.conf$" "$LOCAL_TMP/upload.txt" || {
    echo "deploy: app-versions.conf arrived with a different checksum; stopping" >&2
    exit 1
}
for f in $PENDING; do
    want=$(git -C "$ROOT" show "$SHA:server/db/migrations/$f" | shasum -a 256 | cut -d' ' -f1)
    grep -q "^$want  $f$" "$LOCAL_TMP/upload.txt" || {
        echo "deploy: $f arrived with a different checksum; stopping" >&2
        exit 1
    }
done
for p in $(sed -n 's/^present: //p' "$LOCAL_TMP/upload.txt"); do
    grep -qxF "${p%.sql}" <<<"$APPLIED" || {
        echo "deploy: /opt/kagua/db/migrations holds $p, which the server has not applied; remove it first" >&2
        exit 1
    }
done
echo "checksums match"

if [ -n "$PENDING" ]; then
    echo "== rehearsal (as kagua, rolled back)"
    REHEARSAL=$(remote "rehearse migrations" <<SH
set -e
{ echo 'SET ROLE kagua;'
  echo "SET lock_timeout = '5s';"
  echo 'BEGIN;'
  for f in $PENDING; do grep -v -x -e 'BEGIN;' -e 'COMMIT;' "$STAGE/\$f"; done
  echo "SELECT 'rehearsal passed' AS result;"; echo 'ROLLBACK;'
} > $STAGE/rehearsal.sql
sudo -u postgres psql -d kagua -v ON_ERROR_STOP=1 -q -f $STAGE/rehearsal.sql
SH
)
    echo "$REHEARSAL"
    # sh has no pipefail, so require the row the last statement prints.
    grep -q 'rehearsal passed' <<<"$REHEARSAL" || { echo "deploy: the rehearsal did not finish; stopping" >&2; exit 1; }
fi

# Row 92: the daily removal of old pre-deploy dumps, from the release's own unit files. A
# release older than v0.7.3 has none, and the step is skipped.
PRUNE_UNITS="kagua-prune-dumps.service kagua-prune-dumps.timer"
for u in $PRUNE_UNITS; do
    if ! git -C "$ROOT" cat-file -e "$SHA:server/deploy/systemd/$u" 2>/dev/null; then PRUNE_UNITS=""; fi
done

echo
echo "Ready to change the server:"
echo "  - snapshot the database and the running jar to $BACKUPS/"
[ -n "$PENDING" ] && echo "  - apply:$PENDING"
echo "  - set the latest versions in $APP_VERSIONS_CONF: Kagua $LATEST_KAGUA, Fundi Bora $LATEST_FUNDI, PesaLog $LATEST_TRACKER (minimums unchanged)"
echo "  - mark the prompt cache ($PROMPT_CACHE) out of date, so the next assessment fetches the prompts on main"
echo "  - install $RELEASE (${SHA:0:7}) and restart the service"
[ -n "$PRUNE_UNITS" ] && echo "  - after the check: install and start kagua-prune-dumps.timer, which deletes $BACKUPS/pre-deploy-*.dump older than 2 days, daily"
read -r -p "Go ahead? [y/N] " answer </dev/tty
[ "$answer" = y ] || { echo "Nothing changed on the server."; exit 0; }

echo "== snapshot"
# The dump's start, on the server's clock and in UTC (row 93): what a restore from it gives the
# reapply step, which compares it with times the server wrote. Printed on the box just before
# pg_dump starts, and read back from the step's output.
SNAPSHOT=$(remote "snapshot" <<SH
set -e
install -d -m 0700 -o postgres -g postgres $BACKUPS
df -h $BACKUPS | tail -1
echo "dump begun \$(date -u +%Y-%m-%dT%H:%M:%SZ)"
sudo -u postgres pg_dump -Fc -f $BACKUPS/pre-deploy-$RUN_ID.dump kagua
cp /opt/kagua/kagua.jar $BACKUPS/kagua-pre-deploy-$RUN_ID.jar
ls -lh $BACKUPS/pre-deploy-$RUN_ID.dump $BACKUPS/kagua-pre-deploy-$RUN_ID.jar
# The app versions this deploy replaces, if the server has any yet.
if [ -f $APP_VERSIONS_CONF ]; then cp $APP_VERSIONS_CONF $BACKUPS/app-versions-pre-deploy-$RUN_ID.conf; fi
SH
)
echo "$SNAPSHOT"
DUMP_UTC=$(sed -n 's/^dump begun //p' <<<"$SNAPSHOT")
DONE="snapshot taken"

if [ -n "$PENDING" ]; then
    echo "== apply"
    remote "apply migrations" <<SH
set -e
cd $STAGE && install -m 0644$PENDING /opt/kagua/db/migrations/
bash /opt/kagua/db/apply.sh
SH
    DONE="snapshot taken, migrations applied"
fi

echo "== install $RELEASE"
# What kagua-deploy does, but from the jar uploaded and checked above rather than a fresh
# download, and with the commit in VERSION so the health check reports it. Before the
# restart, so the new jar starts with the new latest versions and an out-of-date prompt
# cache: systemd reads the versions only after daemon-reload, and the server fetches a prompt
# again only when its cached copy is a day old. The cached files are dated 1970 rather than
# deleted, so the server still has them if GitHub cannot be reached at the next assessment
# (it serves a stale copy before the copy compiled into the jar).
DONE="$DONE, install started"
remote "install jar" <<SH
set -e
install -D -m 0644 $STAGE/app-versions.conf $APP_VERSIONS_CONF
systemctl daemon-reload
echo "app versions set: latest Kagua $LATEST_KAGUA, Fundi Bora $LATEST_FUNDI, PesaLog $LATEST_TRACKER"
touch -d @0 $PROMPT_CACHE/* 2>/dev/null || true
echo "prompt cache marked out of date"
install -o kagua -g kagua -m 0640 $STAGE/kagua.jar /opt/kagua/kagua.jar
echo "$RELEASE@${SHA:0:7}" > /opt/kagua/VERSION
chown kagua:kagua /opt/kagua/VERSION
systemctl restart kagua
i=0
until curl -fsS --max-time 5 http://127.0.0.1:8080/healthz >/dev/null 2>&1; do
    if ! systemctl is-active --quiet kagua; then
        echo "service died during startup:"; journalctl -u kagua -n 30 --no-pager; exit 1
    fi
    i=\$((i + 1))
    if [ \$i -ge 30 ]; then
        echo "not answering /healthz after 60s:"; journalctl -u kagua -n 30 --no-pager; exit 1
    fi
    sleep 2
done
echo "kagua is up"
SH
DONE="$DONE, app versions set, prompt cache marked out of date, jar installed"

echo "== check"
remote "check" <<SH
set -e
deep=\$(curl -fsS http://127.0.0.1:8080/healthz/deep)
echo "\$deep"
echo "\$deep" | grep -q "$RELEASE@${SHA:0:7}" || { echo "healthz/deep does not report $RELEASE@${SHA:0:7}"; exit 1; }
for f in $PENDING; do
    echo "\$deep" | grep -q "\${f%.sql}" || { echo "healthz/deep does not list \$f"; exit 1; }
done
# What a phone reads to decide whether to show "A new version is available".
for triple in kagua:$LATEST_KAGUA:$MINIMUM_KAGUA fundi:$LATEST_FUNDI:$MINIMUM_FUNDI tracker:$LATEST_TRACKER:$MINIMUM_TRACKER; do
    app=\${triple%%:*}
    rest=\${triple#*:}
    want=\${rest%%:*}
    minimum=\${rest#*:}
    config=\$(curl -fsS "http://127.0.0.1:8080/v1/auth/config?app=\$app")
    echo "config \$app: \$config"
    echo "\$config" | grep -q "\"latest\":\$want[,}]" || { echo "/v1/auth/config reports a latest other than \$want for \$app"; exit 1; }
    echo "\$config" | grep -q "\"minimum\":\$minimum[,}]" || { echo "/v1/auth/config reports a minimum other than \$minimum for \$app"; exit 1; }
done
echo "errors logged since the restart:"
journalctl -u kagua --since '3 min ago' -p err --no-pager | tail -20
rm -rf $STAGE
SH
DONE="$DONE, checked"
echo "Deployed $RELEASE (${SHA:0:7})."
echo "Backups: $BACKUPS/pre-deploy-$RUN_ID.dump (begun $DUMP_UTC) and $BACKUPS/kagua-pre-deploy-$RUN_ID.jar"

# Row 92: install the daily removal of old pre-deploy dumps (server/deploy/systemd/), here,
# after the check, so nothing in it can stand between the dump and the migrations or hold up
# the new jar. Safe on every deploy: the same files are installed again, daemon-reload reads
# them, and enabling a timer already enabled and running changes nothing. The first deploy
# installs and starts it; its first run is at the server's next midnight, within 30 minutes,
# and removes every dump then older than 2 days. This step lists those already past 2 days.
# This deploy's dump is never among them. Each later deploy re-enables the timer if someone
# stopped it. A failure is printed and does not fail the deploy, which has finished; the next
# deploy tries again.
prune_timer_script() {
    local u b64
    echo "set -e"
    echo "mkdir -p $STAGE"
    # Every file decoded before any is installed, so a file that cannot be read leaves both
    # installed units as they were.
    for u in $PRUNE_UNITS; do
        b64=$(git -C "$ROOT" show "$SHA:server/deploy/systemd/$u" | base64 | tr -d '\n')
        if [ -z "$b64" ]; then
            echo "rm -rf $STAGE; echo 'deploy: could not read $u from $RELEASE' >&2; exit 1"
            return
        fi
        echo "echo '$b64' | base64 -d > $STAGE/$u"
    done
    for u in $PRUNE_UNITS; do
        echo "install -m 0644 -o root -g root $STAGE/$u /etc/systemd/system/$u"
    done
    echo "rm -rf $STAGE"
    echo "systemctl daemon-reload"
    echo "systemctl enable --now kagua-prune-dumps.timer"
    echo "systemctl list-timers kagua-prune-dumps.timer --no-pager"
    echo "echo 'Dumps already older than 2 days (the next run removes these, and any that pass 2 days before it):'"
    echo "find $BACKUPS -maxdepth 1 -type f -name 'pre-deploy-*.dump' -mmin +2880 -printf '  %f\\n'"
}
if [ -n "$PRUNE_UNITS" ]; then
    echo
    echo "== dump removal timer"
    # remote exits on failure; as the last part of a pipeline it runs in a subshell, so that
    # exit ends only this step, as for the package check below.
    if ! prune_timer_script | remote "install dump removal timer"; then
        echo "deploy: kagua-prune-dumps.timer was not installed; the deploy itself finished. The next deploy tries again." >&2
    fi
fi

# The package security check (SSCS asked for one at every deploy, 9 November 2026).
# unattended-upgrades installs security updates on its own; this confirms it still runs
# and shows what it leaves: PostgreSQL and PostGIS upgrades and reboots wait for a
# maintenance window. It runs no apt-get update, which would rewrite the package lists:
# apt-check and apt-cache read the lists as apt-daily.timer last refreshed them, so
# "pending" means pending as of the refresh time it prints. Every command only reads
# (apt may rebuild its own binary cache in /var/cache/apt). A failing command prints its
# error and the check goes on; the script always exits 0, so the step never fails.
package_check_script() {
    cat <<'SH'
echo "-- package lists last refreshed"
stamp=/var/lib/apt/periodic/update-success-stamp
date -r "$stamp" '+%Y-%m-%d %H:%M %Z' 2>&1 || echo "unknown"

echo "-- pending updates (apt-check)"
sec=unknown
if out=$(timeout 120 /usr/lib/update-notifier/apt-check --human-readable 2>&1); then
    echo "$out"
    # Without --human-readable it prints "<all>;<security>" on stderr.
    sec=$(timeout 120 /usr/lib/update-notifier/apt-check 2>&1 >/dev/null | tail -n 1 | cut -s -d';' -f2)
    case "$sec" in ''|*[!0-9]*) sec=unknown ;; esac
else
    echo "apt-check failed: $out"
fi
if [ "$sec" != 0 ] && [ "$sec" != unknown ]; then
    echo "security updates by package (first 40):"
    apt list --upgradable 2>/dev/null | grep -e '-security' | head -n 40 | sed 's/^/  /'
fi

echo "-- PostgreSQL and PostGIS packages (installed, then candidate if newer)"
pg=0
# The second status letter says whether a package is installed; the first is what apt
# wants, which is "h" for a package held back with apt-mark hold. Held packages are the
# ones waiting for a maintenance window, so they must stay in the report.
pkgs=$(dpkg-query -W -f='${db:Status-Abbrev} ${Package}\n' 'postgresql*' 'postgis*' 2>/dev/null |
    awk 'substr($1, 2, 1) == "i" { print $2 }')
if [ -z "$pkgs" ]; then
    echo "dpkg-query found no installed postgresql or postgis packages"
    pg=unknown
fi
for p in $pkgs; do
    pol=$(timeout 60 apt-cache policy "$p" 2>&1)
    inst=$(echo "$pol" | awk '$1 == "Installed:" { print $2; exit }')
    cand=$(echo "$pol" | awk '$1 == "Candidate:" { print $2; exit }')
    if [ -z "$inst" ] || [ -z "$cand" ]; then
        echo "  $p: apt-cache policy failed: $(echo "$pol" | head -n 3)"
    elif [ "$inst" = "$cand" ] || [ "$cand" = "(none)" ]; then
        printf '  %-36s %s\n' "$p" "$inst"
    else
        printf '  %-36s %s -> %s (pending)\n' "$p" "$inst" "$cand"
        pg=$((pg + 1))
    fi
done

echo "-- reboot"
if [ -e /var/run/reboot-required ]; then
    reboot=yes
    echo "required, flagged $(date -r /var/run/reboot-required '+%Y-%m-%d %H:%M %Z' 2>&1)"
    if [ -r /var/run/reboot-required.pkgs ]; then
        echo "requested by:"
        sort -u /var/run/reboot-required.pkgs | sed 's/^/  /'
    fi
else
    reboot=no
    echo "not required"
fi

echo "-- unattended-upgrades"
case "$(dpkg-query -W -f='${db:Status-Abbrev}' unattended-upgrades 2>&1)" in
    ?i*) uu_pkg=yes; echo "package installed" ;;
    *) uu_pkg=no; echo "package not installed" ;;
esac
[ -e /etc/apt/apt.conf.d/20auto-upgrades ] || echo "/etc/apt/apt.conf.d/20auto-upgrades is missing"
# The values apt uses, from 20auto-upgrades and any other file that sets them.
periodic=$(apt-config dump 2>&1 | grep -E '^APT::Periodic::(Update-Package-Lists|Unattended-Upgrade) ')
echo "${periodic:-APT::Periodic::Unattended-Upgrade is not set}"
uu_val=$(echo "$periodic" | sed -n 's/^APT::Periodic::Unattended-Upgrade "\(.*\)";$/\1/p' | tail -n 1)
# apt-daily-upgrade.timer starts each run; unattended-upgrades.service only finishes an
# interrupted run at shutdown, so its "inactive" is normal.
for u in apt-daily.timer apt-daily-upgrade.timer unattended-upgrades.service; do
    printf '  %-30s %s, %s\n' "$u" "$(systemctl is-enabled "$u" 2>&1)" "$(systemctl is-active "$u" 2>&1)"
done
timer=$(systemctl is-enabled apt-daily-upgrade.timer 2>&1)
echo "apt-daily-upgrade.service last finished: $(systemctl show apt-daily-upgrade.service -p ExecMainExitTimestamp --value 2>&1)"
log=/var/log/unattended-upgrades/unattended-upgrades.log
last=$(grep -h 'Starting unattended upgrades script' "$log.1" "$log" 2>/dev/null | tail -n 1 | cut -c1-16)
echo "last run in $log: ${last:-none found}"
[ -r "$log" ] && echo "its last line: $(tail -n 1 "$log")"
if [ "$uu_pkg" = yes ] && [ -n "$uu_val" ] && [ "$uu_val" != 0 ] && [ "$timer" = enabled ]; then
    uu=enabled
else
    uu="NOT enabled"
fi

echo
echo "Security updates pending: $sec; PostgreSQL/PostGIS updates pending: $pg; reboot required: $reboot; unattended upgrades: $uu (last run ${last:-unknown})."
if [ "$sec" != 0 ] || [ "$pg" != 0 ] || [ "$reboot" = yes ] || [ "$uu" != enabled ]; then
    echo "Nothing was changed. Pending updates and reboots wait for a maintenance window outside pilot hours, after a snapshot."
fi
exit 0
SH
}

echo
echo "== package security check (read-only)"
# remote exits on failure. As the last part of a pipeline it runs in a subshell, so that
# exit ends only the check, and the deploy, already finished, still exits 0.
if ! package_check_script | remote "package security check"; then
    echo "deploy: the package security check did not complete; the deploy itself finished." >&2
fi
