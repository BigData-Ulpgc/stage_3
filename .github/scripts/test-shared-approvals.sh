#!/usr/bin/env bash
# Tests of shared-approvals.sh with fixture PRs, no network: .github/scripts/test-shared-approvals.sh
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

HEAD=aaaaaaa1111111111111111111111111111111111
OLD=bbbbbbb2222222222222222222222222222222222

# case <name> <expected exit> <files, comma-separated> <reviews: user:STATE:commit ...>
case_() {
    local name=$1 expected=$2 files=$3; shift 3
    local dir="$tmp/$name"; mkdir -p "$dir"
    printf '{"user":{"login":"danirodriguezz"},"head":{"sha":"%s"}}' "$HEAD" > "$dir/pr.json"
    jq -n --arg f "$files" '$f | split(",") | map({filename: .})' > "$dir/files.json"
    local reviews='[]'
    for r in "$@"; do
        IFS=: read -r user state commit <<<"$r"
        reviews=$(jq --arg u "$user" --arg s "$state" --arg c "$commit" '. + [{user:{login:$u},state:$s,commit_id:$c}]' <<<"$reviews")
    done
    echo "$reviews" > "$dir/reviews.json"
    FIXTURES="$dir" "$here/shared-approvals.sh" o/r 1 > "$dir/out" 2>&1
    local got=$?
    if [[ $got == "$expected" ]]; then
        echo "ok   $name"
    else
        echo "FAIL $name: exit $got, expected $expected"; sed 's/^/     /' "$dir/out"; failures=$((failures + 1))
    fi
}

case_ adapter-only-no-review         0 "adapters/index-local/src/A.java,adapters/index-local/pom.xml"
case_ module-pom-is-not-shared       0 "adapters/http/pom.xml,adapters/search-local/pom.xml"
case_ domain-pom-is-shared           1 "core/domain/pom.xml"
case_ root-pom-needs-two             1 "pom.xml" "Cafabri:APPROVED:$HEAD"
case_ port-with-two-approvals        0 "core/application/port/IndexWriter.java" "Cafabri:APPROVED:$HEAD" "Perdomin38:APPROVED:$HEAD"
case_ use-case-is-not-shared         0 "core/application/IndexBatchUseCase.java"
case_ domain-one-approval            1 "core/domain/Book.java" "Perdomin38:APPROVED:$HEAD"
case_ author-approval-does-not-count 1 "apps/worker/Main.java" "danirodriguezz:APPROVED:$HEAD" "Cafabri:APPROVED:$HEAD"
case_ stale-approval-does-not-count  1 "docs/adr/0002.md" "Cafabri:APPROVED:$OLD" "Perdomin38:APPROVED:$HEAD"
case_ changes-requested-after        1 "deploy/infra/x.yml" "Cafabri:APPROVED:$HEAD" "Perdomin38:APPROVED:$HEAD" "Cafabri:CHANGES_REQUESTED:$HEAD"
case_ comment-after-approval-keeps   0 "api/contracts/c.md" "Cafabri:APPROVED:$HEAD" "Perdomin38:APPROVED:$HEAD" "Cafabri:COMMENTED:$HEAD"
case_ re-approval-after-push         0 ".github/workflows/ci.yml" "Cafabri:APPROVED:$OLD" "Cafabri:APPROVED:$HEAD" "Perdomin38:APPROVED:$HEAD"
case_ dismissed-does-not-count       1 "pom.xml" "Cafabri:DISMISSED:$HEAD" "Perdomin38:APPROVED:$HEAD"
case_ same-person-twice-is-one       1 "pom.xml" "Cafabri:APPROVED:$HEAD" "Cafabri:APPROVED:$HEAD"

if (( failures > 0 )); then echo "$failures case(s) failed"; exit 1; fi
echo "all cases passed"
