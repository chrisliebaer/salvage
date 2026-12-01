#!/bin/sh
# Test crane for salvage.
# The crane prints CRANE_OUTPUT to stdout, copies the backed up volume to /target and exits with CRANE_EXIT_CODE.
# The optional CRANE_PARTIAL_OUTPUT is printed by the same printf call after CRANE_OUTPUT, without a trailing newline.
set -eu

printf '%s\n%s' "$CRANE_OUTPUT" "${CRANE_PARTIAL_OUTPUT:-}"
cp -a /salvage/volume/. /target/
exit "$CRANE_EXIT_CODE"
