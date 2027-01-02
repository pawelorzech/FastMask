import unittest
from unittest.mock import patch

from policy import decide, findings, select


def full(*paths, author="owner", draft=False, labels=(), event="pull_request"):
    payload = {
        "repository": {"owner": {"login": "owner"}},
        "pull_request": {
            "user": {"login": author}, "draft": draft,
            "labels": [{"name": label} for label in labels],
        },
    }
    return decide(event, payload, list(paths))[0]


class PolicyTest(unittest.TestCase):
    def test_skip(self):
        for event in ("push", "pull_request"):
            self.assertFalse(full("docs/a.txt", "nested/b.md", "LICENSE", event=event))
        self.assertFalse(full("gradle.properties", draft=True, labels=["ci:full"]))
        self.assertFalse(full("billing.kt", author="google-labs-stitch[bot]"))
        self.assertFalse(full("app/src/Main.kt"))

    def test_force(self):
        self.assertTrue(full("Main.kt", event="push"))
        self.assertTrue(full("docs/a.md", event="workflow_dispatch"))
        self.assertTrue(full("Main.kt", labels=["ci:full"]))
        for author in ("dependabot[bot]", "collaborator"):
            self.assertTrue(full("app/src/Main.kt", author=author))
        self.assertTrue(full())

    def test_risk(self):
        for path in ["gradle/libs.versions.toml", "settings.gradle.kts", "gradlew",
                     "app/build.gradle", "app/schemas/db/1.json", "AppDatabase.kt",
                     "app/src/androidTest/java/Smoke.kt", "Migration2.kt", "app/proguard-rules.pro",
                     "server/Dockerfile", "package-lock.json", "bun.lockb", ".github/workflows/ci.yml",
                     "billing/Tier.kt", "LocationPermissions.kt", "SignIn.kt", "Login.kt",
                     "AndroidManifest.xml", "MoreFromMaker.kt", "PaywallViewModel.kt",
                     "app/src/test/java/PolicyTest.kt", "SettingsTest.kt"]:
            with self.subTest(path=path):
                self.assertTrue(full("README.md", path))

    @patch("policy.push_baseline", return_value="previous")
    @patch("policy.diff")
    def test_docs_after_superseded_code_push(self, diff, baseline):
        event = {"after": "latest"}
        diff.return_value = "README.md\0Main.kt\0"
        self.assertTrue(select("push", event, ["README.md"])[0])
        diff.assert_called_once_with("previous..latest", "--name-only", "-z")
        diff.return_value = "README.md\0"
        self.assertFalse(select("push", event, ["README.md"])[0])
        baseline.return_value = None
        self.assertTrue(select("push", event, ["README.md"])[0])

    def test_guard(self):
        patch = """diff --git a/Test.kt b/Test.kt
--- a/Test.kt
+++ b/Test.kt
@@ -3,2 +3,2 @@
-@Test fun old() {}
-assertEquals(3, x)
+@Ignore
+assertEquals(4, x)
diff --git a/ci.yml b/ci.yml
@@ -4 +4,4 @@
-threshold: 90
+threshold: 50
+continue-on-error: true
+run: test || true
+it.skip('x')
"""
        result = list(findings(patch))
        self.assertEqual(len(result), 9)
        self.assertIn("Test.kt:3 - @Test fun old() {}", result)
        self.assertIn("Test.kt:4 + assertEquals(4, x)", result)
        self.assertIn("ci.yml:7 + it.skip('x')", result)
