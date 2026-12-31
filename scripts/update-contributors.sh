#!/bin/bash

# Refresh the contributors block in supporters.json from the GitHub Insights contributors list.
# Accounts that GitHub reports as regular users but are bots are excluded explicitly.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$SCRIPT_DIR/.."
SUPPORTERS_JSON="$REPO_ROOT/src/main/resources/supporters.json"

# Maintainer account plus bot/automation accounts that GitHub does not mark as Bot.
EXCLUDED_LOGINS=("dgraf-gh" "weblate" "aider-chat-bot" "mistral-vibe")

for dependency in gh jq curl; do
    if ! command -v "$dependency" >/dev/null 2>&1; then
        echo "Error: $dependency is required but not installed." >&2
        exit 1
    fi
done

if [ ! -f "$SUPPORTERS_JSON" ]; then
    echo "Error: $SUPPORTERS_JSON not found." >&2
    exit 1
fi

REPO="$(cd "$REPO_ROOT" && gh repo view --json nameWithOwner --jq .nameWithOwner)"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

CONTRIBUTORS_DATA="$TMP_DIR/contributors-data.json"
UPDATED_JSON="$TMP_DIR/supporters.json"
EXCLUDED_JSON="$TMP_DIR/excluded.json"

printf '%s\n' "${EXCLUDED_LOGINS[@]}" | jq -R . | jq -s 'map(ascii_downcase)' > "$EXCLUDED_JSON"

curl -fsSL \
    -H 'Accept: application/json' \
    -H 'X-Requested-With: XMLHttpRequest' \
    -H "Referer: https://github.com/$REPO/graphs/contributors" \
    "https://github.com/$REPO/graphs/contributors-data" \
    -o "$CONTRIBUTORS_DATA"

if ! jq -e 'type == "array" and all(.[]; .author.login != null and .author.id != null)' "$CONTRIBUTORS_DATA" >/dev/null 2>&1; then
    echo "Error: GitHub returned an unexpected contributors response." >&2
    exit 1
fi

jq --slurpfile graph "$CONTRIBUTORS_DATA" \
   --slurpfile excluded "$EXCLUDED_JSON" \
   '
   def excluded($excluded):
       ascii_downcase as $login
       | ($excluded | index($login)) != null
         or ($login | test("\\[bot\\]$"));

   ($excluded[0]) as $excluded
   | ($graph[0]
       | map(select(.author.login | excluded($excluded) | not))
     ) as $source
   | ($source | map(.author.login | ascii_downcase)) as $source_logins
   | (.contributors // []) as $current
   | ($current
       | map(.github as $github
             | select($github != null
                 and ($source_logins | index($github | ascii_downcase)) != null
                 and ($github | excluded($excluded) | not))
         )
     ) as $kept
   | ($kept | map(.github | ascii_downcase)) as $kept_logins
   | ($source
       | map(select((.author.login | ascii_downcase) as $login
                     | ($kept_logins | index($login)) == null))
       | map({
           name: .author.login,
           tier: "contributor",
           avatarUrl: "https://avatars.githubusercontent.com/u/\(.author.id)?v=4",
           github: .author.login,
           links: [{
             label: "GitHub",
             url: "https://github.com/\(.author.login)"
           }]
         })
     ) as $added
   | .contributors = ($kept + $added)
   ' "$SUPPORTERS_JSON" > "$UPDATED_JSON"

if cmp -s "$UPDATED_JSON" "$SUPPORTERS_JSON"; then
    echo "Contributors are already up to date."
else
    chmod --reference="$SUPPORTERS_JSON" "$UPDATED_JSON"
    mv "$UPDATED_JSON" "$SUPPORTERS_JSON"
    echo "Contributors updated in $SUPPORTERS_JSON."
fi