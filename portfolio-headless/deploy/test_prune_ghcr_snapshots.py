from datetime import datetime, timedelta, timezone
import unittest
from unittest.mock import call, patch

import prune_ghcr_snapshots as prune

NOW = datetime(2026, 12, 11, tzinfo=timezone.utc)
CURRENT = "aabbccddeeff"
REPOSITORY = "example/vibefolium"


def version(number, age, *tags):
    return {
        "id": number,
        "name": f"sha256:{number:064x}",
        "created_at": (NOW - timedelta(days=age)).isoformat(),
        "metadata": {"container": {"tags": list(tags)}},
    }


class SnapshotRetentionTest(unittest.TestCase):
    def test_only_old_single_sha_tags_beyond_the_retention_limit_are_eligible(self):
        old = [version(i, 30 + i, f"{i:012x}") for i in range(1, 8)]
        pinned = version(10, 90, "111122223333")
        release = version(11, 90, "0.3.0")
        release_and_sha = version(12, 90, "dddd00001111", "0.2.0")
        untagged = version(13, 90)
        current = version(14, 0, "snapshot", CURRENT)

        candidates = prune.expired_versions(
            [old[5], pinned, release_and_sha, current, *old[:5], untagged, release, old[6]],
            CURRENT,
            {"111122223333"},
            NOW,
        )

        self.assertEqual(candidates, old[5:])

    def test_recent_versions_are_kept_even_beyond_the_count_limit(self):
        versions = [version(100, 0, "snapshot", CURRENT)]
        versions += [version(i, i, f"{i:012x}") for i in range(1, 7)]
        eligible = version(7, 30, "000000000007")
        versions.append(eligible)

        self.assertEqual(prune.expired_versions(versions, CURRENT, set(), NOW), [eligible])

    def test_incomplete_snapshot_publication_cannot_delete_from_either_package(self):
        eligible = [version(i, 40 + i, f"{i:012x}") for i in range(1, 8)]
        headless = [version(100, 0, "snapshot", CURRENT), *eligible]
        web = [version(101, 0, "snapshot", "000000000099"), *eligible]
        with (
            patch("sys.argv", ["prune", REPOSITORY, CURRENT]),
            patch.object(prune, "published_image_tags", return_value=set()),
            patch.object(prune, "github_pages", side_effect=[headless, web]),
            patch.object(prune, "gh_api") as api,
        ):
            with self.assertRaisesRegex(ValueError, "snapshot does not point"):
                prune.main()
        api.assert_not_called()

    def test_deletes_only_the_selected_package_version(self):
        old = [version(i, 30 + i, f"{i:012x}") for i in range(1, 7)]
        published = [version(100, 0, "snapshot", CURRENT), *old]
        with (
            patch("sys.argv", ["prune", REPOSITORY, CURRENT]),
            patch.object(prune, "published_image_tags", return_value=set()),
            patch.object(prune, "github_pages", side_effect=[published, published]),
            patch.object(prune, "gh_api", side_effect=[old[-1], None, old[-1], None]) as api,
        ):
            prune.main()

        headless = "users/example/packages/container/vibefolium-headless/versions/6"
        web = "users/example/packages/container/vibefolium-web/versions/6"
        self.assertEqual(api.call_args_list, [
            call(headless), call(headless, "--method", "DELETE"),
            call(web), call(web, "--method", "DELETE"),
        ])

    def test_rechecks_tags_before_deleting_a_version(self):
        old = [version(i, 30 + i, f"{i:012x}") for i in range(1, 7)]
        published = [version(100, 0, "snapshot", CURRENT), *old]
        retagged = version(6, 36, "000000000006", "1.2.0")
        with (
            patch("sys.argv", ["prune", REPOSITORY, CURRENT]),
            patch.object(prune, "published_image_tags", return_value=set()),
            patch.object(prune, "github_pages", side_effect=[published, published]),
            patch.object(prune, "gh_api", return_value=retagged) as api,
        ):
            prune.main()

        self.assertEqual(api.call_count, 2)
        self.assertTrue(all(not call.kwargs and len(call.args) == 1 for call in api.call_args_list))


if __name__ == "__main__":
    unittest.main()
