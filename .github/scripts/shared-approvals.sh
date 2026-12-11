#!/usr/bin/env bash
# shared-approvals check (DR-04, plan §8.3): a PR that touches a shared zone needs the approval
# of the OTHER two members, not one. CODEOWNERS cannot ask for two approvals only in some
# folders (with several owners, one is enough), so this check does it.
#
#   .github/scripts/shared-approvals.sh <owner/repo> <pr-number>
#
# Exit 0: no shared zone touched, or at least REQUIRED distinct approvals on the PR's current
# head commit from people other than the author. Exit 1 otherwise, saying what is missing.
# With FIXTURES=<dir> it reads pr.json, files.json and reviews.json from there instead of the
# GitHub API (test-shared-approvals.sh).
set -euo pipefail

REQUIRED=${REQUIRED:-2}

# The shared zones of plan §5.3 (and the CI itself: changing it must not be easier than what it
# protects). Module poms belong to their module's owner; only the parent pom is shared.
SHARED='^(pom\.xml$|core/domain/|core/application/port/|apps/worker/|api/contracts/|deploy/infra/|docs/adr/|\.github/)'

repo=${1:?usage: shared-approvals.sh <owner/repo> <pr-number>}
pr=${2:?usage: shared-approvals.sh <owner/repo> <pr-number>}

api() {    # api <fixture-name> <path> <jq-filter>
    if [[ -n "${FIXTURES:-}" ]]; then
        jq -r "$3" "$FIXTURES/$1.json"
    else
        gh api --paginate "$2" --jq "$3"
    fi
}

files=$(api files "repos/$repo/pulls/$pr/files" '.[].filename')
shared=$(grep -E "$SHARED" <<<"$files" || true)
if [[ -z "$shared" ]]; then
    echo "No shared zone touched: the approval required by the branch rule is enough."
    exit 0
fi

author=$(api pr "repos/$repo/pulls/$pr" '.user.login')
head=$(api pr "repos/$repo/pulls/$pr" '.head.sha')

# The LAST decisive review of each reviewer counts (an APPROVED followed by CHANGES_REQUESTED
# does not approve; comments do not change it), only if it is on the current head commit and
# its author is not the PR's author.
approvers=$(api reviews "repos/$repo/pulls/$pr/reviews" \
        '.[] | select(.state != "COMMENTED" and .state != "PENDING") | [.user.login, .state, .commit_id] | @tsv' \
    | awk -F'\t' -v author="$author" '$1 != author { last[$1] = $2 "\t" $3 } END { for (u in last) print u "\t" last[u] }' \
    | awk -F'\t' -v head="$head" '$2 == "APPROVED" && $3 == head { print $1 }' \
    | sort)
count=$(grep -c . <<<"$approvers" || true)

echo "Shared zones touched (plan §5.3):"
while IFS= read -r file; do echo "  $file"; done <<<"$shared"
echo "Approvals on ${head:0:7} by others than $author: $count of $REQUIRED${approvers:+ (}$(paste -sd, - <<<"$approvers")${approvers:+)}"

if (( count < REQUIRED )); then
    echo "::error::This PR touches a shared zone and needs $REQUIRED approvals from the other members; it has $count."
    exit 1
fi
