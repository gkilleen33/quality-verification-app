#!/bin/bash
# Releases a version in one command: checks the release's pull request, asks, merges it,
# tags the merge, pushes the tag, watches the build the tag starts, and lists what it
# published. It replaces the clicking on the pull request's web page and the tag typed by
# hand.
#
#   tools/release.sh 0.7.2                   # merge release/v0.7.2's pull request and tag v0.7.2
#   tools/release.sh 0.7.2 --check           # run every check and change nothing
#   tools/release.sh 0.7.2 --pr 131          # the pull request is on a branch with another name
#   tools/release.sh 0.7.2 --migration-read  # the pull request adds a migration, and its SQL was read
#   tools/release.sh 0.7.2 --bypass          # merge without a code owner's approval (see below)
#   tools/release.sh 0.7.2 --tag-only        # main already holds 0.7.2: tag it and watch the build
#
# Needs git, gh (signed in) and jq. Run it from a terminal: the question before the merge
# reads from the terminal, so nothing can answer it unattended. Nothing changes before the
# answer; after it, the script stops at the first failure and says what was done and what
# to run next.
#
# It does not deploy. tools/deploy.sh <tag> installs the release's server jar and sets the
# latest app versions the server reports, which is what tells a phone on an older release
# that a new one exists; that holds for a release that changed only the apps too.
#
# Why one script: the order matters and has gone wrong by hand. The tag has to sit on a
# commit whose app/build.gradle.kts carries the same versionName, or the publish job
# refuses it (the first v0.2.0 build failed this way); the merge has to be of the commit
# the checks ran on; and a migration cannot be undone by reverting code, so a pull request
# that adds one is refused until someone says its SQL was read.
#
# --bypass: main requires a code owner's approval. Without the flag, a pull request nobody
# has approved is refused. With it, the merge uses the administrator override
# (gh pr merge --admin), for the person the repository's owner has allowed to do so, and
# the script says so before asking.
set -euo pipefail

REPO=gkilleen33/quality-verification-app
WORKFLOW=build-apk.yml
ROOT=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
DONE="nothing"

VERSION=""
PR=""
CHECK=no
TAG_ONLY=no
MIGRATION_READ=no
BYPASS=no
while [ $# -gt 0 ]; do
    case "$1" in
        --check) CHECK=yes ;;
        --tag-only) TAG_ONLY=yes ;;
        --migration-read) MIGRATION_READ=yes ;;
        --bypass) BYPASS=yes ;;
        --pr)
            [ $# -ge 2 ] || { echo "release: --pr takes a pull request number" >&2; exit 1; }
            shift; PR=$1 ;;
        -h|--help) sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        -*) echo "release: unknown option $1 (try --help)" >&2; exit 1 ;;
        *)
            [ -z "$VERSION" ] || { echo "release: two versions given: $VERSION and $1" >&2; exit 1; }
            VERSION="${1#v}" ;;
    esac
    shift
done
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || {
    echo "release: give the version as 0.7.2 or v0.7.2 (try --help)" >&2
    exit 1
}
[ -z "$PR" ] || [[ "$PR" =~ ^[0-9]+$ ]] || { echo "release: --pr takes a pull request number" >&2; exit 1; }
[ "$TAG_ONLY" = no ] || [ -z "$PR" ] || { echo "release: --tag-only merges nothing, so --pr has no meaning with it" >&2; exit 1; }
TAG="v$VERSION"

# On any exit before the end, say how far it got and what to do next.
finish() {
    local code=$?
    [ "$code" -eq 0 ] && return
    echo >&2
    case "$DONE" in
        nothing)
            echo "release: stopped. Nothing was merged or tagged." >&2 ;;
        merged)
            echo "release: stopped after the merge. main holds the release; there is no tag yet." >&2
            echo "  Tag it and watch the build:   tools/release.sh $VERSION --tag-only" >&2 ;;
        moved)
            echo "release: stopped after the merge. main holds the release and a later commit; there is no tag." >&2
            echo "  Look at what landed after the merge. If main's newest commit is the one to release:" >&2
            echo "  tools/release.sh $VERSION --tag-only" >&2 ;;
        tagged)
            echo "release: stopped after pushing $TAG. The build was started by the tag and may still be running." >&2
            echo "  See it:   gh run list --repo $REPO --workflow $WORKFLOW --branch $TAG" >&2
            echo "  A failed build leaves the tag in place: fix main, then delete the tag on GitHub and" >&2
            echo "  locally before releasing again." >&2 ;;
    esac
}
trap finish EXIT

# The versionName and versionCode an app's build file carries at a commit. Empty when the
# file or the line is missing, which the checks below report.
version_name() {
    git -C "$ROOT" show "$1:$2/build.gradle.kts" 2>/dev/null |
        grep -oE 'versionName = "[^"]+"' | head -n 1 | cut -d'"' -f2 || true
}
version_code() {
    git -C "$ROOT" show "$1:$2/build.gradle.kts" 2>/dev/null |
        grep -oE 'versionCode = [0-9]+' | head -n 1 | grep -oE '[0-9]+' || true
}

# Every failed check is collected and shown together, so one run says all that is wrong.
PROBLEMS=""
problem() { PROBLEMS="$PROBLEMS  - $*"$'\n'; }

echo "== checks"
for tool in git gh jq; do
    command -v "$tool" >/dev/null || { echo "release: $tool is not installed" >&2; exit 1; }
done
gh auth status >/dev/null 2>&1 || { echo "release: gh is not signed in; run: gh auth login" >&2; exit 1; }
git -C "$ROOT" fetch -q --force origin main "+refs/tags/*:refs/tags/*"
MAIN=$(git -C "$ROOT" rev-parse origin/main)

# Asked of GitHub, not of the local copy: a tag someone else pushed counts. On its own
# line, so that a failed question stops the script and is not read as "no such tag".
REMOTE_TAG=$(git -C "$ROOT" ls-remote --tags origin "refs/tags/$TAG")
if [ -n "$REMOTE_TAG" ]; then
    problem "the tag $TAG already exists on GitHub"
fi

# The two apps a tag names. PesaLog (tracker/) numbers its versions on its own.
check_versions() {
    local commit=$1 app name
    for app in app fundi; do
        name=$(version_name "$commit" "$app")
        [ "$name" = "$VERSION" ] || problem "$app/build.gradle.kts has versionName \"${name:-none}\", not \"$VERSION\""
    done
}

NUMBER=""
HEAD_SHA=""
MIGRATIONS=""
SERVER_FILES=0
if [ "$TAG_ONLY" = yes ]; then
    check_versions "$MAIN"
    echo "main is at ${MAIN:0:7}: $(git -C "$ROOT" log -1 --format=%s "$MAIN")"
else
    SELECTOR="${PR:-release/$TAG}"
    if ! PR_JSON=$(gh pr view "$SELECTOR" --repo "$REPO" \
        --json number,title,url,state,isDraft,baseRefName,headRefName,headRefOid,mergeable,reviewDecision,statusCheckRollup); then
        echo "release: found no pull request for $SELECTOR (use --pr <number> if its branch has another name)" >&2
        exit 1
    fi
    NUMBER=$(jq -r .number <<<"$PR_JSON")
    HEAD_SHA=$(jq -r .headRefOid <<<"$PR_JSON")
    HEAD_REF=$(jq -r .headRefName <<<"$PR_JSON")
    echo "pull request #$NUMBER: $(jq -r .title <<<"$PR_JSON")"
    echo "  $(jq -r .url <<<"$PR_JSON")"
    echo "  branch $HEAD_REF at ${HEAD_SHA:0:7}"

    state=$(jq -r .state <<<"$PR_JSON")
    [ "$state" = OPEN ] || problem "the pull request is $state, not open (if it is merged, use --tag-only)"
    [ "$(jq -r .isDraft <<<"$PR_JSON")" = false ] || problem "the pull request is still a draft"
    base=$(jq -r .baseRefName <<<"$PR_JSON")
    [ "$base" = main ] || problem "the pull request targets $base, not main"
    [ -n "$PR" ] || [ "$HEAD_REF" = "release/$TAG" ] || problem "the branch is $HEAD_REF, not release/$TAG"
    case "$(jq -r .mergeable <<<"$PR_JSON")" in
        MERGEABLE) ;;
        CONFLICTING) problem "the branch conflicts with main" ;;
        *) problem "GitHub has not yet worked out whether the branch merges cleanly; run this again in a minute" ;;
    esac

    # Every check GitHub ran on the branch's last commit must have finished and passed.
    # At least one must have succeeded: a pull request whose only checks were skipped has
    # not been tested.
    passed=$(jq -r '[.statusCheckRollup[] | select(.conclusion == "SUCCESS" or .state == "SUCCESS")] | length' <<<"$PR_JSON")
    [ "$passed" -gt 0 ] || problem "no check has succeeded on ${HEAD_SHA:0:7}"
    failing=$(jq -r '.statusCheckRollup[]
        | if .__typename == "CheckRun" then
            select(.status != "COMPLETED"
                or (.conclusion != "SUCCESS" and .conclusion != "SKIPPED" and .conclusion != "NEUTRAL"))
            | "\(.name) (\(.status | ascii_downcase), \(.conclusion | if . == null or . == "" then "no result" else ascii_downcase end))"
          else
            select(.state != "SUCCESS") | "\(.context) (\(.state | ascii_downcase))"
          end' <<<"$PR_JSON")
    if [ -n "$failing" ]; then
        while IFS= read -r line; do problem "check not passed: $line"; done <<<"$failing"
    fi

    review=$(jq -r '.reviewDecision // ""' <<<"$PR_JSON")
    # --bypass stands in for an approval nobody has given yet. It does not overrule a
    # reviewer who read the change and asked for something different.
    if [ "$review" = CHANGES_REQUESTED ]; then
        problem "a reviewer has requested changes; --bypass does not overrule that"
    elif [ "$review" != APPROVED ] && [ "$BYPASS" = no ]; then
        problem "no code owner has approved it (review: ${review:-none}); ask for the approval, or pass --bypass"
    fi

    # The branch's last commit, fetched so its files can be read without checking it out.
    git -C "$ROOT" fetch -q origin "refs/pull/$NUMBER/head"
    git -C "$ROOT" cat-file -e "$HEAD_SHA^{commit}" 2>/dev/null || {
        echo "release: could not fetch ${HEAD_SHA:0:7}; was the branch pushed again just now?" >&2
        exit 1
    }
    # The checks ran on the branch as it is. If main has commits the branch lacks, the
    # merge would be a combination nothing tested, and the tag would sit on it.
    git -C "$ROOT" merge-base --is-ancestor "$MAIN" "$HEAD_SHA" ||
        problem "main has commits the branch lacks; merge main into the branch, push, and let the checks run again"
    check_versions "$HEAD_SHA"
    for app in app fundi; do
        old=$(version_code "$MAIN" "$app")
        new=$(version_code "$HEAD_SHA" "$app")
        if [ -z "$old" ] || [ -z "$new" ]; then
            problem "could not read versionCode in $app/build.gradle.kts"
        elif [ "$new" -le "$old" ]; then
            problem "$app/build.gradle.kts has versionCode $new, which is not above main's $old"
        fi
    done

    FILES=$(git -C "$ROOT" diff --name-only "$MAIN...$HEAD_SHA")
    MIGRATIONS=$(grep -E '^server/db/migrations/' <<<"$FILES" || true)
    SERVER_FILES=$(grep -cE '^(server|shared)/' <<<"$FILES" || true)
    echo "  $(grep -c . <<<"$FILES" || true) files changed, $SERVER_FILES of them under server/ or shared/"
    if [ -n "$MIGRATIONS" ]; then
        echo "  migrations:"
        while IFS= read -r line; do echo "    $line"; done <<<"$MIGRATIONS"
        [ "$MIGRATION_READ" = yes ] || problem "it adds or changes a migration; read the SQL line by line, then pass --migration-read"
    fi
fi

if [ -n "$PROBLEMS" ]; then
    echo >&2
    echo "release: $TAG cannot be released yet:" >&2
    printf '%s' "$PROBLEMS" >&2
    exit 1
fi
echo "all checks passed"
if [ "$CHECK" = yes ]; then
    echo "Check only: nothing was merged or tagged."
    exit 0
fi

echo
echo "Ready to release $TAG:"
if [ "$TAG_ONLY" = yes ]; then
    echo "  - tag main (${MAIN:0:7}) as $TAG and push the tag"
else
    if [ "$review" = APPROVED ]; then
        echo "  - merge pull request #$NUMBER into main (approved by a code owner)"
    else
        echo "  - merge pull request #$NUMBER into main WITHOUT a code owner's approval (--bypass)"
    fi
    echo "  - tag the merge as $TAG and push the tag"
fi
echo "  - the tag starts the build that publishes the $TAG release: the three APKs, the server jar,"
echo "    and the Play bundles"
read -r -p "Type $TAG to go ahead: " answer </dev/tty
[ "$answer" = "$TAG" ] || { echo "Nothing was merged or tagged."; exit 0; }

if [ "$TAG_ONLY" = yes ]; then
    SHA=$MAIN
else
    echo "== merge"
    # --match-head-commit: merge the commit the checks above read, or nothing. A merge
    # commit, as every earlier pull request on main.
    merge_args=(--repo "$REPO" --merge --match-head-commit "$HEAD_SHA")
    if [ "$review" != APPROVED ]; then merge_args+=(--admin); fi
    gh pr merge "$NUMBER" "${merge_args[@]}" || {
        echo "release: GitHub refused the merge. If the web page lets you merge it, do that," >&2
        echo "  then run: tools/release.sh $VERSION --tag-only" >&2
        exit 1
    }
    # From here main holds the merge, whatever happens to the steps below.
    DONE=merged
    SHA=""
    for _ in $(seq 1 20); do
        SHA=$(gh pr view "$NUMBER" --repo "$REPO" --json state,mergeCommit \
            --jq 'select(.state == "MERGED") | .mergeCommit.oid') || SHA=""
        [ -z "$SHA" ] || break
        sleep 3
    done
    [ -n "$SHA" ] || { echo "release: GitHub does not yet report the merge of #$NUMBER" >&2; exit 1; }
    echo "merged as ${SHA:0:7}"
    git -C "$ROOT" fetch -q origin main
    MAIN=$(git -C "$ROOT" rev-parse origin/main)
    # The tag goes on the merge itself. If main has moved on, something else landed in the
    # same minute, and which commit to release is a person's decision.
    [ "$MAIN" = "$SHA" ] || {
        DONE=moved
        echo "release: main is at ${MAIN:0:7}, past the merge ${SHA:0:7}; not tagging." >&2
        exit 1
    }
    PROBLEMS=""
    check_versions "$SHA"
    [ -z "$PROBLEMS" ] || { printf 'release: after the merge:\n%s' "$PROBLEMS" >&2; exit 1; }
fi

echo "== tag"
# A plain tag on the commit, as v0.3.0 and every release since. Pushed as commit:tag, with
# no tag made locally first: a leftover local tag of the same name (from a release that
# failed and was deleted on GitHub only) would otherwise stop the script here, after the
# merge. GitHub refuses the push if the tag exists there.
git -C "$ROOT" push origin "$SHA:refs/tags/$TAG"
DONE=tagged
echo "pushed $TAG at ${SHA:0:7}"

echo "== build"
# The tag's run can take a few seconds to appear, and waits its turn behind the nightly
# build the merge started (the publish job runs one at a time).
RUN=""
for _ in $(seq 1 36); do
    RUN=$(gh run list --repo "$REPO" --workflow "$WORKFLOW" --branch "$TAG" --event push --limit 5 \
        --json databaseId,headSha --jq "map(select(.headSha == \"$SHA\")) | .[0].databaseId // empty") || RUN=""
    [ -z "$RUN" ] || break
    sleep 5
done
[ -n "$RUN" ] || { echo "release: no build for $TAG appeared within three minutes" >&2; exit 1; }
echo "watching run $RUN (about ten minutes; Ctrl-C stops the watching, not the build)"
# Polled here rather than with gh run watch, which redraws the whole terminal and so
# wipes the checks printed above.
state=""
printf 'building'
for _ in $(seq 1 120); do
    state=$(gh run view "$RUN" --repo "$REPO" --json status,conclusion \
        --jq '.status + " " + (.conclusion // "")' 2>/dev/null) || state=""
    case "$state" in completed*) break ;; esac
    printf '.'
    sleep 20
done
echo
[ "$state" = "completed success" ] || {
    echo "release: the build for $TAG did not succeed (${state:-still running after 40 minutes}):" >&2
    echo "  https://github.com/$REPO/actions/runs/$RUN" >&2
    exit 1
}

echo "== published"
gh release view "$TAG" --repo "$REPO" --json url,assets --jq '.url, (.assets[] | "  " + .name)'
DONE=published
echo
echo "Released $TAG (${SHA:0:7})."
echo "Play bundles, for uploading in Play Console:"
echo "  gh run download $RUN --repo $REPO --name play-bundles-$TAG --dir <a folder>"
echo "Server: tools/deploy.sh $TAG installs this release's jar and tells phones on an older"
echo "  release that $TAG exists."
if [ "$TAG_ONLY" = no ]; then
    echo "  $SERVER_FILES of this release's changed files are under server/ or shared/."
fi
if [ -n "$MIGRATIONS" ]; then
    echo "  This release adds migrations; the deploy rehearses them and asks before applying."
fi
