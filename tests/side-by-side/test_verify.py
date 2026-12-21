import unittest
from unittest.mock import patch
import verify


class PreflightTest(unittest.TestCase):
    def setUp(self):
        self.a = {"package": verify.STABLE, "sha256": "a"*64, "signer": "b"*64, "debuggable": True}
        self.b = {"package": verify.PREVIEW, "sha256": "c"*64, "signer": "d"*64, "debuggable": False}

    def pair(self, a=None, b=None, check_a="a"*64, check_b="c"*64, stable_signer="b"*64, signer="d"*64):
        verify.validate_artifacts(a or self.a, b or self.b, check_a, check_b, stable_signer, signer)

    def test_expected_pair(self):
        self.pair()

    def test_preview_cannot_have_same_package(self):
        with self.assertRaisesRegex(ValueError, "distinct preview"):
            self.pair(b=dict(self.b, package=verify.STABLE))

    def test_unexpected_archive_bytes_and_signer_fail(self):
        with self.assertRaisesRegex(ValueError, "exact expected pair"):
            self.pair(check_b="e"*64)
        with self.assertRaisesRegex(ValueError, "unexpected stable signer"):
            self.pair(stable_signer="e"*64)
        with self.assertRaisesRegex(ValueError, "unexpected preview signer"):
            self.pair(signer="e"*64)

    def test_debug_preview_fails(self):
        with self.assertRaisesRegex(ValueError, "must not enable debug"):
            self.pair(b=dict(self.b, debuggable=True))

    def test_reject_physical_adb_target_before_any_shell_command(self):
        with patch.object(verify.subprocess, "check_output", return_value="List of devices attached\nDEVICEHELLO\tdevice\n") as cmd:
            with self.assertRaisesRegex(ValueError, "single disposable emulator"):
                verify.Device("phone")
            cmd.assert_called_once_with(["adb", "devices"], text=True)

    def test_reject_emulator_with_preexisting_apps_before_changes(self):
        def fake_shell(*args):
            answers = {("getprop", "ro.kernel.qemu"): "1", ("getprop", "ro.build.version.sdk"): "34",
                       ("am", "get-current-user"): "0", ("pm", "list", "packages", "-3", "--user", "0"):
                       "package:com.openmind.harness"}
            return answers[args]
        with patch.object(verify.subprocess, "check_output", return_value="List of devices attached\nemulator-5554\tdevice\n"):
            with patch.object(verify.Device, "shell", side_effect=fake_shell):
                with self.assertRaisesRegex(ValueError, "preexisting user apps"):
                    verify.Device("phone")

    def test_installed_hash_and_package_scoped_path(self):
        good = {"package": verify.PREVIEW, "sha256": "c"*64, "uid": 10201,
                "dataDir": "/data/user/0/com.openmind.harness.preview"}
        verify.validate_install_identity(self.b, good)
        with self.assertRaisesRegex(ValueError, "exact expected artifact"):
            verify.validate_install_identity(self.b, dict(good, sha256="b"*64))
        with self.assertRaisesRegex(ValueError, "storage identity"):
            verify.validate_install_identity(self.b, dict(good, dataDir="/data/user/0/com.openmind.harness"))


if __name__ == "__main__":
    unittest.main()
