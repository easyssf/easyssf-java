#!/usr/bin/env bash
# Checks the links of the Markdown files as the docs job of the CI does (.github/workflows/ci.yml),
# with lychee (https://github.com/lycheeverse/lychee) and its configuration .lychee.toml: links to
# other files and their anchors, and links to the web, which are called.
#
#   etc/check-links.sh            all Markdown files
#   etc/check-links.sh README.md  the given files
#
# Further arguments go to lychee, --offline for instance to leave the web out.
set -euo pipefail

cd "$(dirname "$0")/.."

if ! command -v lychee >/dev/null 2>&1; then
  echo "lychee is not installed: brew install lychee, or cargo install lychee" >&2
  exit 127
fi

if [ $# -eq 0 ]; then
  set -- '**/*.md'
fi
exec lychee --config .lychee.toml "$@"
