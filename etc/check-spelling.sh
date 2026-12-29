#!/usr/bin/env bash
# Checks the spelling of the Markdown files as the docs job of the CI does
# (.github/workflows/ci.yml), with typos (https://github.com/crate-ci/typos) and its configuration
# _typos.toml. typos knows misspellings and not words, so what it reports is either wrong or an
# identifier that belongs into _typos.toml.
#
#   etc/check-spelling.sh            the Markdown files git knows
#   etc/check-spelling.sh README.md  the given files
#
# Further arguments go to typos, --write-changes for instance to correct what it finds.
set -euo pipefail

cd "$(dirname "$0")/.."

if ! command -v typos >/dev/null 2>&1; then
  echo "typos is not installed: brew install typos-cli, or cargo install typos-cli" >&2
  exit 127
fi

if [ $# -eq 0 ]; then
  # the files of the repository, not what a build or scratch/ left behind
  git ls-files -z -- '*.md' | xargs -0 typos --config _typos.toml
  echo "no misspelling in $(git ls-files -- '*.md' | wc -l | tr -d ' ') Markdown file(s)"
  exit 0
fi
exec typos --config _typos.toml "$@"
