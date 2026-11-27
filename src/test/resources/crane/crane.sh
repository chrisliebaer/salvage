#!/bin/sh
# Test crane for salvage.
# The crane prints CRANE_OUTPUT to stdout, copies the backed up volume to /target and exits with CRANE_EXIT_CODE.
set -eu

printf '%s\n' "$CRANE_OUTPUT"
cp -a /salvage/volume/. /target/
exit "$CRANE_EXIT_CODE"
