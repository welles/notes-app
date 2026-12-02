#!/usr/bin/env bash
# Prints the full commit of the server image the home server runs: the tag sha-<short> of the stack notes in
# welles/nixos-config (public). Prints nothing if that is no commit tag or the commit is unknown here
# (needs a full clone: actions/checkout with fetch-depth 0).
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
compose=$(curl -fsSL https://raw.githubusercontent.com/welles/nixos-config/main/modules/stacks/notes/docker-compose.yaml || true)
short=$(grep -oP 'image: ghcr\.io/welles/notes:sha-\K[0-9a-f]+' <<< "$compose" || true)
[[ -n "$short" ]] || exit 0
git rev-parse -q --verify "$short^{commit}" 2>/dev/null || true
