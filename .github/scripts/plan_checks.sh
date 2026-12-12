#!/usr/bin/env bash
# Says which of ci.yml's checks the change at hand can affect, as name=value lines.
#   plan_checks.sh            the checked-out commit against its first parent (a pull request or a merge)
#   plan_checks.sh < list     with FILES_FROM_STDIN=1: a list of changed files, to try it out
set -euo pipefail

say() { # python frontend e2e lint, then the systems for the tests and for the smoke test
  printf 'python=%s\nfrontend=%s\ne2e=%s\nlint=%s\ntest_on=%s\ne2e_on=%s\n' "$1" "$2" "$3" "$4" "$5" "$6"
}
LINUX='["ubuntu-latest"]'
TEST_ALL='["ubuntu-latest","windows-latest","macos-latest"]'
E2E_ALL='["ubuntu-latest","windows-latest"]'

if [ -n "${FILES_FROM_STDIN:-}" ]; then
  files="$(cat)"
else
  # A merge whose files are exactly what its pull request passed with is not tested again.
  if [ "${GITHUB_EVENT_NAME:-}" = push ] && branch="$(git rev-parse -q --verify HEAD^2)" &&
    [ "$(git rev-parse 'HEAD^{tree}')" = "$(git rev-parse "$branch^{tree}")" ]; then
    # A pull request into another branch was tested together with that branch's files.
    into="$(gh api "repos/$GITHUB_REPOSITORY/commits/$branch/pulls" --jq '[.[].base.ref] | unique | join(" ")' || true)"
    passed=0
    [ "$into" = main ] && passed="$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs?head_sha=$branch&event=pull_request&status=success" --jq .total_count || echo 0)"
    if [ "$passed" -gt 0 ]; then
      echo "Passed in its pull request" >&2
      say no no no no "$LINUX" "$LINUX"
      exit 0
    fi
  fi
  base=HEAD^1
  # A push can bring several commits: compare with what was there before it.
  if [ "${GITHUB_EVENT_NAME:-}" = push ] && [ -n "${BEFORE:-}" ]; then
    if git fetch -q --depth=1 origin "$BEFORE" 2>/dev/null; then base="$BEFORE"; else base=""; fi
  fi
  if [ -z "$base" ] || ! files="$(git diff --name-only "$base" HEAD)"; then
    echo "Cannot tell what changed: everything runs" >&2
    say yes yes yes yes "$TEST_ALL" "$E2E_ALL"
    exit 0
  fi
fi
echo "Changed:" >&2
echo "$files" >&2

touches() { grep -qE "$1" <<<"$files"; }
python=no frontend=no e2e=no lint=no test_on="$LINUX" e2e_on="$LINUX"
touches '\.py$|^pyproject\.toml$|ruff' && lint=yes
if touches '^(selects/|tests/|packaging/|examples/|pyproject\.toml$)'; then python=yes test_on="$TEST_ALL"; fi
touches '^frontend/' && frontend=yes
if touches '^(selects/|frontend/|pyproject\.toml$)'; then e2e=yes e2e_on="$E2E_ALL"; fi
# The checks themselves changed: each runs once, to see that it still works.
if touches '^\.github/(workflows/ci\.yml|scripts/plan_checks\.sh)$'; then python=yes frontend=yes e2e=yes lint=yes; fi
say "$python" "$frontend" "$e2e" "$lint" "$test_on" "$e2e_on"
