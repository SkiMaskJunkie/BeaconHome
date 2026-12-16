#!/usr/bin/env bash
# Usage: release-test-build.sh [tag]
# Marks a test build (GitHub pre-release) as the latest release. Without a tag: the newest test build whose
# commit is on the checked-out branch (main, or master for SmartTube). Run from a full clone of main.
set -euo pipefail
WANT="${1:-}"
REPO="${GITHUB_REPOSITORY}"
gh release list --repo "$REPO" --limit 100 --json tagName,createdAt,isPrerelease,isDraft \
  --jq 'map(select(.isPrerelease and (.isDraft | not))) | sort_by(.createdAt) | reverse | .[].tagName' > tests.txt
if [ ! -s tests.txt ]; then echo "No test builds waiting: nothing to release."; exit 0; fi
PICK=""
while read -r t; do
  [ -n "$WANT" ] && [ "$t" != "$WANT" ] && continue
  sha=$(gh api "repos/$REPO/git/ref/tags/$t" --jq '.object.sha')
  # an annotated tag points at a tag object; follow it to the commit
  if [ "$(gh api "repos/$REPO/git/ref/tags/$t" --jq '.object.type')" = "tag" ]; then
    sha=$(gh api "repos/$REPO/git/tags/$sha" --jq '.object.sha')
  fi
  if git merge-base --is-ancestor "$sha" HEAD 2>/dev/null; then PICK="$t"; break; fi
  echo "Skipping $t: built from ${sha::7}, which isn't on $(git rev-parse --abbrev-ref HEAD) (an unmerged branch)."
  [ -n "$WANT" ] && { echo "::error::$t wasn't built from $(git rev-parse --abbrev-ref HEAD), so it can't be released." >&2; exit 1; }
done < tests.txt
if [ -z "$PICK" ]; then echo "::error::No test build from $(git rev-parse --abbrev-ref HEAD) found${WANT:+ (looked for $WANT)}." >&2; exit 1; fi
TITLE=$(gh release view "$PICK" --repo "$REPO" --json name --jq '.name' | sed 's/ (test)$//')
NOTES=$(gh release view "$PICK" --repo "$REPO" --json body --jq '.body' \
  | sed -E 's/^Test build from [^ ]+ \(commit ([0-9a-f]+)\), not released to everyone yet\./Built from commit \1./; s/^Test build, not released to everyone yet\. //')
gh release edit "$PICK" --repo "$REPO" --prerelease=false --latest --title "$TITLE" --notes "$NOTES"
echo "Released $PICK to everyone."
echo "### Released $PICK to everyone" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
