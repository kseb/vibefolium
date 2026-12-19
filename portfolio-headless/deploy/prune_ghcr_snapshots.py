"""Remove old versions whose only GHCR tag is a snapshot build's commit SHA."""

import argparse
from datetime import datetime, timedelta, timezone
import json
import re
import subprocess
import sys

SHA_TAG = re.compile(r"[0-9a-f]{12}")
KEEP_RECENT = 5
MINIMUM_AGE = timedelta(days=30)


def gh_api(path, *options):
    output = subprocess.check_output(["gh", "api", *options, path], text=True)
    return json.loads(output) if output else None


def github_pages(path):
    return [entry for page in gh_api(path, "--paginate", "--slurp") for entry in page]


def published_image_tags(repository):
    """Keep builds requested through explicit vibefolium/image-* Git tags."""
    commits = set()
    for ref in github_pages(f"repos/{repository}/git/matching-refs/tags/vibefolium/image-"):
        target = ref["object"]
        while target["type"] == "tag":
            target = gh_api(f"repos/{repository}/git/tags/{target['sha']}")["object"]
        if target["type"] != "commit":
            raise ValueError(f"{ref['ref']} does not point to a commit")
        commits.add(target["sha"][:12])
    return commits


def tags(version):
    return version["metadata"]["container"]["tags"]


def expired_versions(versions, current, pinned, now):
    if not any({"snapshot", current}.issubset(tags(version)) for version in versions):
        raise ValueError(f"snapshot does not point to the just-published image {current}")

    snapshots = []
    for version in versions:
        version_tags = tags(version)
        if len(version_tags) != 1:
            continue
        tag = version_tags[0]
        if SHA_TAG.fullmatch(tag) and tag not in pinned:
            created = datetime.fromisoformat(version["created_at"].replace("Z", "+00:00"))
            snapshots.append((created, version))

    snapshots.sort(key=lambda item: (item[0], item[1]["id"]), reverse=True)
    return [
        version
        for created, version in snapshots[KEEP_RECENT:]
        if now - created >= MINIMUM_AGE
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository")
    parser.add_argument("snapshot_tag")
    args = parser.parse_args()
    if not SHA_TAG.fullmatch(args.snapshot_tag):
        parser.error("snapshot_tag must be a 12-character lowercase Git SHA")

    owner = args.repository.split("/")[0]
    pinned = published_image_tags(args.repository)
    now = datetime.now(timezone.utc)
    deletions = []
    for component in ("headless", "web"):
        package = f"users/{owner}/packages/container/vibefolium-{component}"
        versions = github_pages(f"{package}/versions?per_page=100")
        deletions.extend(
            (package, version)
            for version in expired_versions(versions, args.snapshot_tag, pinned, now)
        )

    for package, version in deletions:
        endpoint = f"{package}/versions/{version['id']}"
        latest = gh_api(endpoint)
        if tags(latest) != tags(version) or latest["name"] != version["name"]:
            print(f"Skipping {endpoint} because the version changed", flush=True)
            continue
        gh_api(endpoint, "--method", "DELETE")
        print(f"Deleted {package.rsplit('/', 1)[-1]}:{tags(version)[0]}", flush=True)

    if not deletions:
        print("No snapshot versions are eligible for cleanup.")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, subprocess.CalledProcessError) as error:
        sys.exit(f"Snapshot cleanup failed: {error}")
