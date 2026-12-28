"""tv_emulator.sh makes the AVD android-emulator-runner v2.38.0 made, with the values the workflows gave it.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "tv_emulator.sh"


class TvEmulatorTest(unittest.TestCase):
    def test_the_actions_avd(self):
        text = SCRIPT.read_text(encoding="utf-8")
        # src/emulator-manager.ts: hw.cpu.ncore (cores, default 2), hw.ramSize, hw.heapSize, disk.dataPartition.size.
        self.assertIn(r"printf 'hw.cpu.ncore=2\nhw.ramSize=2048M\ndisk.dataPartition.size=6000M\n'", text)
        self.assertIn("printf 'hw.heapSize=%s\\n' \"$heap\"", text)
        self.assertNotIn("vm.heapSize", text)
        self.assertIn('--device tv_1080p', text)
        # The action's default emulator options and port.
        self.assertIn("-port 5554 -avd \"$avd\" -no-window -gpu swiftshader_indirect -no-snapshot -noaudio", text)
        self.assertIn("-no-boot-anim", text)
        for setting in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            self.assertIn(f"settings put global {setting} 0.0", text)

    def test_only_the_boot_is_tried_again(self):
        text = SCRIPT.read_text(encoding="utf-8")
        self.assertIn("for try in 1 2 3; do", text)
        self.assertNotIn("tv_drive", text)


if __name__ == "__main__":
    unittest.main()
