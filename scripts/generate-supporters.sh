#!/bin/bash

# Convert supporters.json into SUPPORTERS.md (name list grouped by tier).
# supporters.json is maintained by hand; nothing in this script writes to it.
# This script should be run by the "Generate supporters list" CI step.

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$SCRIPT_DIR/.."
SUPPORTERS_JSON="$REPO_ROOT/src/main/resources/supporters.json"
OUTPUT="$REPO_ROOT/SUPPORTERS.md"

ORDERED_TIERS=("Waypoint" "Cartographer" "Atlas")

if [ ! -f "$SUPPORTERS_JSON" ]; then
    echo "Error: $SUPPORTERS_JSON not found. Cannot generate SUPPORTERS.md."
    exit 1
fi

if ! command -v jq &> /dev/null; then
    echo "Error: jq is required but not installed."
    exit 1
fi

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