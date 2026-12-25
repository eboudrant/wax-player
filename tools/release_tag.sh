#!/bin/sh
# May this version be released from the commit that is checked out? (.github/workflows/release.yml): sh tools/release_tag.sh X.Y.Z
# Says "there=false" when it has no tag yet, "there=true" when a run that failed left its tag on this very commit and GitHub has no release
# of it. Anything else is refused: a version is released once. Needs git, and gh with a token.
set -eu
tag="v$1"
if ! git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
  echo "there=false"
  exit 0
fi
if [ "$(git rev-parse "$tag^{commit}")" != "$(git rev-parse HEAD)" ]; then
  echo "::error::Tag $tag already exists, on another commit" >&2
  exit 1
fi
# asked by its answer, not by "it failed": GitHub not answering is no proof that there is no release (a draft is in the list too)
releases=$(gh release list --limit 100 --json tagName --jq '.[].tagName') || { echo "::error::GitHub did not list the releases" >&2; exit 1; }
if printf '%s\n' "$releases" | grep -qx "$tag"; then
  echo "::error::$tag is already released (or has a draft: look at it, and delete the draft first)" >&2
  exit 1
fi
echo "there=true"
