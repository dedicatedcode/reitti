#!/bin/bash

# Convert supporters.json into SUPPORTERS.md (name list grouped by tier),
# fetch GitHub contributors and merge them into supporters.json.
# This script should be run by the "Generate supporters list" CI step.

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$SCRIPT_DIR/.."
SUPPORTERS_JSON="$REPO_ROOT/src/main/resources/supporters.json"
OUTPUT="$REPO_ROOT/SUPPORTERS.md"

GITHUB_REPO="${GITHUB_REPOSITORY:-dedicatedcode/reitti}"
GITHUB_TOKEN="${GITHUB_TOKEN:-}"

ORDERED_TIERS=("Waypoint" "Cartographer" "Atlas")

if [ ! -f "$SUPPORTERS_JSON" ]; then
    echo "Error: $SUPPORTERS_JSON not found. Cannot generate SUPPORTERS.md."
    exit 1
fi

for cmd in jq curl; do
    if ! command -v "$cmd" &> /dev/null; then
        echo "Error: $cmd is required but not installed."
        exit 1
    fi
done

# Fetch GitHub contributors and map them to the supporters page shape
# (no location, so they land on their own orbit).
contributors_json() {
    local api_url="https://api.github.com/repos/$GITHUB_REPO/contributors"
    local headers=""

    if [ -n "$GITHUB_TOKEN" ]; then
        headers="-H \"Authorization: token $GITHUB_TOKEN\""
    fi

    eval "curl -s $headers \"$api_url\"" | jq '[
        .[]
        | select(.type == "User")
        | select(.login != "dependabot[bot]")
        | select(.login != "github-actions[bot]")
        | select(.login != "weblate")
        | select(.login != "aider-chat-bot")
        | select(.login != "dgraf-gh")
        | {
            name: (.name // .login),
            tier: "contributor",
            avatarUrl: .avatar_url,
            github: .login,
            links: [{ label: "GitHub", url: ("https://github.com/" + .login) }]
        }
    ]'
}

# Merge contributors into supporters.json under a dedicated key.
merged="$(cat "$SUPPORTERS_JSON" | jq --argjson contributors "$(contributors_json)" '.contributors = $contributors')"
echo "$merged" > "$SUPPORTERS_JSON"
echo "✓ Contributors merged into supporters.json"

{
    echo "# Supporters"
    echo
    echo "Thank you to everyone who supports Reitti."
    echo

    for tier in "${ORDERED_TIERS[@]}"; do
        names="$(jq -r --arg tier "$tier" '
            [.supporters[]
             | select((.tier // "") | ascii_downcase == ($tier | ascii_downcase))
             | select(.name != null)
             | .name]
            | .[]
        ' "$SUPPORTERS_JSON")"

        if [ -n "$names" ]; then
            echo "## $tier"
            echo
            while IFS= read -r name; do
                [ -n "$name" ] && echo "- $name"
            done <<< "$names"
            echo
        fi
    done

    unassigned="$(jq -r '
        [.supporters[]
         | select((.tier // "") | ascii_downcase | IN("waypoint", "cartographer", "atlas") | not)
         | select(.name != null)
         | .name]
        | .[]
    ' "$SUPPORTERS_JSON")"

    if [ -n "$unassigned" ]; then
        echo "## Supporters"
        echo
        while IFS= read -r name; do
            [ -n "$name" ] && echo "- $name"
        done <<< "$unassigned"
        echo
    fi

    contributorHandles="$(jq -r '
        [.contributors[]
         | select(.github != null)
         | .github]
        | .[]
    ' "$SUPPORTERS_JSON")"

    if [ -n "$contributorHandles" ]; then
        echo "## Contributor"
        echo
        while IFS= read -r handle; do
            [ -n "$handle" ] && echo "- @$handle"
        done <<< "$contributorHandles"
        echo
    fi

    echo "## Become a supporter"
    echo
    echo "Want to see your name here? Support Reitti on:"
    echo
    echo "- [Ko-fi](https://ko-fi.com/danielgraf)"
    echo "- [Patreon](https://www.patreon.com/reitti)"
    echo
} > "$OUTPUT"

echo "✓ SUPPORTERS.md generated (grouped by tier)"