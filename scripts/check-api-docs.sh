#!/usr/bin/env bash
#
# Regression of FB-3 (Stage 2 feedback: the publish and rebuild examples still announced 501 after
# both were implemented). Fails if any document of the running system still expects or announces
# a route that is not implemented. DP-02; the CI runs it in the job api-examples.
#
#   scripts/check-api-docs.sh            # exit 0: clean; exit 1: lists every stale line
#
# What it reads: the OpenAPI files and the inventory (api/), the runnable examples and their
# expected results (http/), the validation script, and every README. Not the report of Stage 2
# (docs/), which describes the past on purpose.

set -uo pipefail
cd "$(dirname "$0")/.." || exit 2

files=$(git ls-files 'api/*.yaml' 'api/*.md' 'http/*' 'scripts/validate-api.sh' 'README.md' '*/README.md')

# A 501 status (not one inside a bigger number such as 204,501), the NOT_IMPLEMENTED code, or
# prose saying that a route is not implemented yet.
pattern='((^|[^0-9,.])501\b|NOT_IMPLEMENTED|not implemented (yet|until))'

stale=$(grep -n -i -E "$pattern" $files || true)
if [[ -n "$stale" ]]; then
    echo "Documents that still announce a route as not implemented (FB-3):"
    echo "$stale" | sed 's/^/  /'
    echo "Fix the document, or implement the route, in the same PR."
    exit 1
fi
echo "check-api-docs: no document announces a 501 ($(wc -w <<<"$files" | tr -d ' ') files checked)"
