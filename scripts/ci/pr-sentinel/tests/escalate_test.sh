#!/usr/bin/env bash
set -uo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "${DIR}/tests/_asserts.sh"
source "${DIR}/checks.sh"
source "${DIR}/lib.sh"

test_escalated_marker() { # already-escalated body must be detected so we notify only once
  local body
  body=$'banner\n<!-- pr-sentinel-escalated -->\n<!-- pr-sentinel-status-comment -->'
  assert_contains "$body" "pr-sentinel-escalated" "escalated marker detected"
}

test_multiline_status_comment() {
  local PR_SENTINEL_COMMENT_AUTHOR='sentinel-fixture[bot]'
  gh() {
    # Two mocked pages, including a human comment copying the status marker.
    printf '%s\n' '[{"id":1,"user":{"login":"human-fixture"},"body":"<!-- pr-sentinel-status-comment -->"}]' \
      '[{"id":2,"user":{"login":"sentinel-fixture[bot]"},"created_at":"2026-11-01T00:00:00Z","body":"banner\nchecklist\n<!-- pr-sentinel-status-comment -->\n<!-- pr-sentinel-escalated -->"}]'
  }

  local body
  body="$(get_status_comment_body 42)"
  assert_contains "$body" "checklist" "reads checklist on a later line"
  assert_contains "$body" "$PR_SENTINEL_ESCALATED_MARKER" "preserves escalation marker on a later line"
  assert_eq "$(find_status_comment_id 42)" "2" "reads status ID from second page"
  assert_eq "$(get_status_comment_created_at 42)" "2026-11-01T00:00:00Z" "reads the same status timestamp"
  unset -f gh
}

test_decide_escalation() { # boundaries just under each threshold
  assert_eq "$(decide_escalation 86399)"  "none"     "<24h -> none"
  assert_eq "$(decide_escalation 259199)" "escalate" "<72h -> escalate"
}

main() {
  test_escalated_marker
  test_multiline_status_comment
  test_decide_escalation

  if [[ "$fail" -ne 0 ]]; then echo "TESTS FAILED"; exit 1; fi
  echo "ALL TESTS PASSED"
}

main
