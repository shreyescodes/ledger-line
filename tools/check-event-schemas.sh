#!/usr/bin/env bash
# Fails if a released event schema was changed, renamed or deleted (ADR-0018).
# Consumers may still read events written with it, so a change needs a new version file.
#
# usage: tools/check-event-schemas.sh <commit that has the released schemas, e.g. origin/main>
set -euo pipefail
cd "$(dirname "$0")/.."

schemas=libs/messaging/src/main/resources/event-schemas
base=$(git rev-parse --verify --quiet "$1^{commit}") || {
    echo "unknown commit: $1" >&2
    exit 2
}
# Everything except added files. Without rename detection a rename shows up as a deletion.
changed=$(git diff --no-renames --diff-filter=a --name-status "$base" HEAD -- "$schemas")
if [[ -n "$changed" ]]; then
    echo "Released event schemas must not change. Add a new version file instead:" >&2
    echo "$changed" >&2
    exit 1
fi
echo "ok    released event schemas are unchanged since $(git rev-parse --short "$base")"
