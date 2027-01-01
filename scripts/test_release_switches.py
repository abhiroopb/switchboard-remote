"""Test release switches with an invented laptop and a fake adb."""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import release_switches as switches


class Switches(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.config = self.root / "system" / "config"
        self.config.mkdir(parents=True)
        self.write("today-actions.json", today_page=True, sender_rules=False, trash_buttons=False, second_read=False)
        self.write("briefings.json", on=True, overnight=False)

    def write(self, name, **data):
        (self.config / name).write_text(json.dumps(data), encoding="utf-8")

    def test_existing_switches_pass(self):
        self.assertEqual(switches.problems(self.root, installing=True), [])

    def test_new_off_switch_requires_its_effect_and_card(self):
        for decision in ({"hides": "Garden cards"}, {"decision_card": "cd-fictional"}):
            with self.subTest(decision=decision):
                self.write("today-actions.json", today_page=True, garden=False, _release_switches={"garden": decision})
                self.assertIn("garden off", switches.problems(self.root)[0])

    def test_an_answered_hold_passes_but_a_hidden_pick_blocks_install(self):
        for picked in (False, True):
            with self.subTest(picked=picked):
                decision = {"hides": "Garden cards", "decision_card": "cd-fictional", "owner_picked": picked}
                self.write("today-actions.json", today_page=True, garden=False, _release_switches={"garden": decision})
                self.assertEqual(switches.problems(self.root), [])
                self.assertEqual(bool(switches.problems(self.root, installing=True)), picked)

    def test_install_refuses_a_missing_source(self):
        (self.config / "today-actions.json").unlink()
        self.assertIn("could not be read", switches.problems(self.root, installing=True)[0])

    def test_release_check_fails_for_an_undocumented_off_switch(self):
        self.write("briefings.json", on=True, overnight=False, greenhouse=False)
        self.assertEqual(switches.main([str(self.root), "--if-present"]), 1)

    def test_device_install_checks_the_picked_layout_before_touching_adb(self):
        git = shutil.which("git")
        git_bash = Path(git).resolve().parent.parent / "bin" / "bash.exe" if git and os.name == "nt" else None
        bash = str(git_bash) if git_bash and git_bash.is_file() else shutil.which("bash")
        if not bash:
            self.skipTest("Bash is unavailable")
        fake = self.root / "fake-adb"
        marker = self.root / "adb-called"
        fake.write_text('#!/bin/sh\nprintf "called" > "$ADB_MARKER"\n', encoding="utf-8", newline="\n")
        fake.chmod(0o700)
        env = dict(os.environ, ADB=fake.as_posix(), ADB_MARKER=marker.as_posix(),
                   PYTHON=Path(sys.executable).as_posix(), SWITCHBOARD_SERVER_ROOT=self.root.as_posix())
        self.write("today-actions.json", today_page=False)
        device = Path(__file__).with_name("device.sh").as_posix()
        blocked = subprocess.run([bash, device, "install", "fake-pixel"], env=env, capture_output=True, text=True)
        self.assertEqual(blocked.returncode, 1, blocked.stderr)
        self.assertIn("selected layout", blocked.stderr)
        self.assertFalse(marker.exists())
        self.write("today-actions.json", today_page=True)
        subprocess.run([bash, device, "install", "fake-pixel"], env=env, capture_output=True, text=True)
        self.assertTrue(marker.is_file())


if __name__ == "__main__":
    unittest.main()
