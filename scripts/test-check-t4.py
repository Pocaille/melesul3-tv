#!/usr/bin/env python3
"""CPU tests of the hardware-report parser. No ADB, Android or generated image is used."""
import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
import os
import subprocess
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("metrics", Path(__file__).with_name("check-t4-metrics.py"))
metrics = importlib.util.module_from_spec(spec)
spec.loader.exec_module(metrics)

DRAW = ("text drawn: viewport=1920x1080 block=860.0,490.0,200.0,100.0 anchor=center "
        "sizePct=5.0 opacity=1.0 nativePx=54.0 lines=1 uptimeMs=1030 latencyMs=30 "
        "hardware=true draws=2 phrase=Été à Montréal")
PERIOD = "frames pixel-tunnel.frag at 320x180: 300 frames in 5.0 s, mean 16.67 ms (60.0 fps), max 17.1 ms, missed 0 (0.0%)\n"


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        base = Path(__file__).resolve().parents[1] / "logs/check-t4-local"
        base.mkdir(parents=True, exist_ok=True)
        self.tmp = tempfile.TemporaryDirectory(dir=base)
        self.addCleanup(self.tmp.cleanup)

    def file(self, name, content):
        p = Path(self.tmp.name, name)
        p.write_text(content)
        return str(p)

    def run_metric(self, mode, *args):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            metrics.run(mode, args)
            return out.getvalue()

    def test_fps_accepts_two_real_periods_at_60(self):
        output = self.run_metric("fps", self.file("log", PERIOD * 2))
        self.assertIn("periods=2", output)

    def test_fps_rejects_missing_periods_slow_frames_excess_misses_and_restart(self):
        for text in (PERIOD, PERIOD.replace("60.0 fps", "30.0 fps") * 2,
                     PERIOD.replace("missed 0", "missed 4") * 2,
                     PERIOD.replace("16.67 ms", "17.21 ms") * 2,
                     PERIOD * 2 + "transition to pixel-tunnel.frag"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                self.run_metric("fps", self.file("log", text))

    def test_box_isolated_miss_passes_only_with_comparable_overlay_cost(self):
        isolated = PERIOD.replace("16.67 ms (60.0 fps)", "16.71 ms (59.8 fps)").replace("missed 0 (0.0%)", "missed 1 (0.3%)")
        baseline = self.file("baseline", PERIOD + isolated)
        self.run_metric("fps", baseline)
        self.run_metric("fps-overlay", self.file("overlay", PERIOD + isolated), baseline)
        self.run_metric("fps-overlay", self.file("overlay", isolated + isolated.replace("missed 1", "missed 2")), baseline)
        with self.assertRaises(ValueError):
            self.run_metric("fps-overlay", self.file("overlay", isolated.replace("missed 1", "missed 2") * 2), baseline)

    def test_overlay_comparison_keeps_absolute_limit_and_requires_valid_baseline(self):
        for before, after in ((PERIOD * 2, PERIOD.replace("missed 0", "missed 2") * 2),
                              (PERIOD.replace("missed 0", "missed 3") * 2, PERIOD.replace("missed 0", "missed 4") * 2),
                              (PERIOD, PERIOD * 2),
                              (PERIOD * 2, PERIOD * 2 + "show shader pixel-tunnel.frag")):
            with self.subTest(before=before, after=after), self.assertRaises(ValueError):
                self.run_metric("fps-overlay", self.file("overlay", after), self.file("baseline", before))
        self.run_metric("fps", self.file("log", PERIOD.replace("missed 0", "missed 3") * 2))
        with self.assertRaises(IndexError):
            self.run_metric("fps-overlay", self.file("log", PERIOD * 2))

    def test_overlay_allowance_is_normalized_per_300_frames(self):
        baseline = self.file("baseline", PERIOD.replace("300 frames", "150 frames") * 2)
        overlay = self.file("overlay", PERIOD.replace("300 frames", "150 frames").replace("missed 0", "missed 1") * 2)
        with self.assertRaises(ValueError):
            self.run_metric("fps-overlay", overlay, baseline)
        # 299 rendered + 1 missed is exactly one missed vsync per 300 expected frames.
        baseline = self.file("baseline", PERIOD * 2)
        overlay = self.file("overlay", PERIOD.replace("300 frames", "299 frames").replace("missed 0", "missed 1") * 2)
        self.run_metric("fps-overlay", overlay, baseline)
        self.run_metric("fps", self.file("limit", PERIOD.replace("300 frames", "297 frames").replace("missed 0", "missed 3") * 2))
        with self.assertRaises(ValueError):
            self.run_metric("fps", self.file("limit", PERIOD.replace("300 frames", "296 frames").replace("missed 0", "missed 3") * 2))

    def test_geometry_uses_native_resolution_and_safe_rectangle(self):
        self.run_metric("geometry", self.file("log", DRAW), "center", "5", "10")

    def test_geometry_rejects_wrong_anchor_and_wrong_pixel_size(self):
        for text in (DRAW.replace("860.0,490.0", "0.0,0.0"), DRAW.replace("nativePx=54.0", "nativePx=9.0")):
            with self.subTest(text=text), self.assertRaises(ValueError):
                self.run_metric("geometry", self.file("log", text), "center", "5", "10")

    def test_image_geometry_requires_requested_anchor_and_safe_bounds(self):
        line = "image placed: viewport=1920x1080 bitmap=1920x1080 block=96,108,200,100 anchor=top-left opacity=0.6 alpha=true"
        self.run_metric("image-geometry", self.file("log", line), "top-left", "5", "10")
        with self.assertRaises(ValueError):
            self.run_metric("image-geometry", self.file("log", line.replace("96,108", "0,0")), "top-left", "5", "10")

    def test_native_requires_both_1080p_and_small_background(self):
        self.run_metric("native", self.file("log", PERIOD + DRAW))
        for text in (DRAW, PERIOD + DRAW.replace("1920x1080", "320x180"),
                     PERIOD + DRAW.replace("hardware=true", "hardware=false")):
            with self.subTest(text=text), self.assertRaises(ValueError):
                self.run_metric("native", self.file("log", text))

    def test_latency_measures_present_not_only_on_draw(self):
        log = self.file("log", "overlay request: uptimeMs=1000\n" + DRAW)
        sf = self.file("sf", "16666666\n1000000000 1040000000 1033000000\n0 9223372036854775807 0\n")
        self.assertIn("presentMs=40.00", self.run_metric("latency", log, sf))

    def test_latency_rejects_100ms_missing_and_invalid_presents(self):
        log = self.file("log", "overlay request: uptimeMs=1000\n" + DRAW)
        for dump in ("16666666\n", "0 9223372036854775807 0\n", "0 1100000000 0\n"):
            with self.subTest(dump=dump), self.assertRaises(ValueError):
                self.run_metric("latency", log, self.file("sf", dump))

    def test_hardware_needs_device_for_both_window_and_surface(self):
        dump = "| Device | com.pocaille.mediaplayer/MainActivity#0 |\n| Device | SurfaceView - com.pocaille.mediaplayer/MainActivity#0 |\n"
        self.run_metric("hardware", self.file("sf", dump))
        for text in (dump.replace("Device", "Client", 1), dump.splitlines()[0], "GLES hardware accelerated: true"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                self.run_metric("hardware", self.file("sf", text))

    def test_real_hk1_truncated_names_and_following_composition_rows(self):
        dump = """ SurfaceView - com.pocaille.mediaplay[...].pocaille.mediaplayer.MainActivity#0
  rel     -2 |     Device |    0    0 1920 1080 |    0.0    0.0  320.0  180.0
- - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - -
 com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0
  rel      0 |     Device |    0    0 1920 1080 |    0.0    0.0 1920.0 1080.0
"""
        self.assertIn("surfaceRows=1", self.run_metric("hardware", self.file("sf", dump)))
        for bad in (dump.replace("Device", "Client", 1), dump.replace("Device", "GLES"),
                    dump.replace("  rel     -2 |     Device", "  unknown |     Device"),
                    dump.replace("  rel     -2 |     Device |    0    0 1920 1080 |    0.0    0.0  320.0  180.0\n", ""),
                    dump.replace("com.pocaille.mediaplay", "org.other.player")):
            with self.subTest(dump=bad), self.assertRaises(ValueError):
                self.run_metric("hardware", self.file("sf", bad))

    def test_full_dump_reads_only_hwc_tables(self):
        # Noise lines from the fps, layer-tree and buffer tables of a real full dump (no composition).
        noise = """  [SurfaceView - com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0] 1457.50 0.000 0.000 0.410
+ BufferLayer (SurfaceView - com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0)
      parent=com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0
"""
        table = """Display 0 HWC layers:
-------------------------------------------------------------------------------
 Layer name
           Z |  Comp Type |   Disp Frame (LTRB) |          Source Crop (LTRB)
-------------------------------------------------------------------------------
 SurfaceView - com.pocaille.mediaplay[...]ivity#0
  rel     -2 |     Device |    0    0 1920 1080 |    0.0    0.0  960.0  540.0
- - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - -
 com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0
  rel      0 |     Device |    0    0 1920 1080 |    0.0    0.0 1920.0 1080.0
- - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - -

h/w composer state:
"""
        buffers = "0x7bed64a560: 2025.00 KiB |  960 ( 960) x  540 |    1 |        2 | 0xf02 | SurfaceView - com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0\n"
        out = self.run_metric("hardware", self.file("sf", noise + table + buffers))
        self.assertIn("windowRows=1 surfaceRows=1", out)
        window = " com.pocaille.mediaplayer/com.pocaille.mediaplayer.MainActivity#0"
        for bad in (table.replace("Device", "Client", 1), table.replace(window, " org.other/org.other.MainActivity#0"),
                    noise + buffers, table.replace(window, " com.pocaille.mediaplayer.hwtest/com.pocaille.mediaplayer.hwtest.HwTestActivity#0")):
            with self.subTest(dump=bad), self.assertRaises(ValueError):
                self.run_metric("hardware", self.file("sf", bad))

    def test_alpha_checks_all_three_bands_and_bitmap_bound(self):
        log = self.file("log", "image placed: viewport=1920x1080 bitmap=1920x1080 block=100,100,600,300 anchor=center opacity=1.0 alpha=true")
        samples = {(400, 150): (240, 32, 160), (400, 250): (136, 48, 128), (400, 350): (32, 64, 96)}
        with patch.object(metrics, "pixels", return_value=(1920, 1080, lambda x, y: samples[(x, y)])):
            self.run_metric("alpha", log, "not-opened.png")
            samples[(400, 350)] = (240, 32, 160)
            with self.assertRaises(ValueError):
                self.run_metric("alpha", log, "not-opened.png")

    def test_review_cannot_pass_from_missing_visual_evidence(self):
        with self.assertRaises(ValueError):
            self.run_metric("review", self.file("review", '{}'))


class VideoDefaultTest(unittest.TestCase):
    def test_both_scripts_prefer_local_1080p30_then_loop_and_keep_explicit_override(self):
        for task in ("T4", "T5"):
            script = Path(__file__).with_name(f"check-{task.lower()}.sh").read_text()
            selection = script[script.index("# Prefer the measured"):script.index("source scripts/lib-adb.sh")]
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                videos = root / "media/videos"
                videos.mkdir(parents=True)
                env = dict(os.environ)
                env.pop(task + "_VIDEO", None)
                def selected(override=None):
                    current = dict(env)
                    if override is not None:
                        current[task + "_VIDEO"] = override
                    return subprocess.check_output(["bash", "-c", selection + '\nprintf "%s" "${' + task + '_VIDEO:-}"'],
                                                   cwd=root, env=current, text=True, timeout=5)
                self.assertEqual("", selected())  # existing box loop remains the final fallback
                (videos / "loop.mp4").touch()
                self.assertEqual("media/videos/loop.mp4", selected())
                (videos / "test-1080p30.mp4").touch()
                self.assertEqual("media/videos/test-1080p30.mp4", selected())
                self.assertEqual("/explicit/clip.mp4", selected("/explicit/clip.mp4"))


if __name__ == "__main__":
    unittest.main()
