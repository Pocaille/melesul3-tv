#!/usr/bin/env python3
"""Local negative controls for T7 evidence parsing and Android shell argument protection. No adb."""
import importlib.util
import json
import os
from pathlib import Path
import shlex
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("metrics", ROOT / "scripts/check-t7-metrics.py")
M = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M)


class EvidenceTest(unittest.TestCase):
    def test_status_assembles_rows_between_complete_markers(self):
        log = 'I menu status: {"open":true,"selected":1}\nI menu row: {"id":"wifi"}\nI menu status end\n'
        self.assertEqual([{"id": "wifi"}], M.menu_state(log)["rows"])

    def test_incomplete_new_status_does_not_accept_old_complete_block(self):
        with self.assertRaises(ValueError):
            M.menu_state('menu status: {"open":true}\nmenu status end\nmenu status: {"open":false}\n')

    def test_absent_status_fails(self):
        with self.assertRaises(ValueError):
            M.menu_state("Activity resumed")

    def test_logcat_row_fragmentation_does_not_lose_a_large_catalog(self):
        log = 'menu status: {"open":true}\n'
        log += ''.join('menu row: '+json.dumps({'id': str(i), 'label': 'network '*10})+'\n' for i in range(250))
        log += 'menu status end\n'
        self.assertEqual(250, len(M.menu_state(log)['rows']))

    @staticmethod
    def draw(ms=99, keys=25, width=1920):
        return f"menu drawn: uptimeMs=900 latencyMs={ms} keys={keys} screen=MAIN selected=0 draws=5 hardware=true viewport={width}x1080"

    def test_latency_99ms_passes_but_100ms_fails(self):
        self.assertIn('max=99 ms', M.latency(self.draw(), 25))
        with self.assertRaises(ValueError):
            M.latency(self.draw(ms=100), 25)

    def test_latency_uses_worst_batch_not_last_or_average(self):
        with self.assertRaises(ValueError):
            M.latency(self.draw(ms=110) + '\n' + self.draw(ms=12), 25)

    def test_missing_draws_samples_or_native_size_fail(self):
        for log in ['', self.draw(keys=1), self.draw(width=960), self.draw().replace('hardware=true', 'hardware=false'), self.draw()+'\nmenu drawn: truncated']:
            with self.assertRaises(ValueError):
                M.latency(log, 25)

    def test_truncated_png_fails_before_decoding(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)/'truncated.png'
            path.write_bytes(b'\x89PNG\r\n\x1a\n' + b'\x00'*12)
            with self.assertRaises(ValueError):
                M.png(path)

    def test_idle_uses_actual_last_key_and_rejects_missing_or_early_close(self):
        with tempfile.TemporaryDirectory() as folder:
            a, b = Path(folder)/'state.json', Path(folder)/'idle.txt'
            a.write_text('{"lastKeyMs":1500}')
            b.write_text('menu closed: reason=idle uptimeMs=31500')
            self.assertIn('elapsed=30000 ms', M.run('idle', [str(a), str(b)]))
            for value in ['', 'menu closed: reason=idle uptimeMs=31499', 'menu closed: reason=idle uptimeMs=31700', 'menu closed: reason=back uptimeMs=31500']:
                b.write_text(value)
                with self.assertRaises(ValueError):
                    M.run('idle', [str(a), str(b)])

    def test_review_requires_all_six_explicit_true_values(self):
        keys = ['menu-readable-background-visible', 'closed-wrong-code-identical', 'shader-change-visible',
                'wifi-current-network', 'password-large-and-clear', 'forget-confirmation']
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)/'review.json'
            path.write_text(json.dumps(dict.fromkeys(keys, True)))
            self.assertIn('6/6', M.run('review', [str(path)]))
            path.write_text(json.dumps(dict.fromkeys(keys, 1)))
            with self.assertRaises(ValueError):
                M.run('review', [str(path)])

    def test_fixture_password_uses_direct_digit_keys_and_save_is_explicit(self):
        keys, r, c = M.keyboard_path('73829164')
        self.assertEqual(['KEYCODE_'+d for d in '73829164'], keys)
        self.assertEqual((0, 0), (r, c))
        keys, r, c = M.keyboard_path('', 'save')
        self.assertEqual((7, 4), (r, c))
        self.assertEqual('KEYCODE_DPAD_CENTER', keys[-1])
        keys, r, c = M.keyboard_path('t7-1110092800-23456', 'done')
        self.assertEqual((7, 3), (r, c))

    def test_android_shell_arguments_survive_both_shells_literally(self):
        script = (ROOT/'scripts/check-t7.sh').read_text()
        functions = '\n'.join(line for line in script.splitlines() if line.startswith(('rq() ', 'S() ')))
        # A records argv without executing anything. shlex parses the second shell's protected command.
        source = functions + '\nA() { printf "%s\\0" "$@"; }\nS printf "%s" "$@"\n'
        args = ['a b', "x'y", '$(touch should-never-run)', '`echo not-executed`', '#FFFFFF', 'Été;*?\\"']
        output = subprocess.check_output(['bash', '-c', source, 'test'] + args)
        argv = output.decode().split('\0')
        self.assertEqual('shell', argv[0])
        self.assertEqual(['printf', '%s'] + args, shlex.split(argv[1]))

    def test_checker_refuses_wrong_apk_before_any_remote_write(self):
        with tempfile.TemporaryDirectory() as folder:
            fake = Path(folder)/'adb'
            calls = Path(folder)/'calls.jsonl'
            fake.write_text('''#!/usr/bin/env python3
import json,os,shlex,sys
args=sys.argv[1:]
with open(os.environ['T7_FAKE_CALLS'],'a') as log: log.write(json.dumps(args)+'\\n')
if args[0]=='connect': sys.exit(0)
if args[:1]==['-s']: args=args[2:]
if args==['get-state']: print('device'); sys.exit(0)
if args[:1]==['shell'] and shlex.split(args[1])[:2]==['dumpsys','package']:
 print('versionName=0.6-t5');sys.exit(0)
sys.exit(90)
''')
            fake.chmod(0o700)
            env = os.environ.copy()
            env.update(ADB=str(fake), T7_FAKE_CALLS=str(calls), BOX='127.0.0.254')
            run = subprocess.run(['bash', 'scripts/check-t7.sh', 'gate'], cwd=ROOT, env=env,
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=15)
            self.assertNotEqual(0, run.returncode)
            self.assertIn('FAIL installed-version', run.stdout)
            operations = [json.loads(line) for line in calls.read_text().splitlines()]
            self.assertEqual(3, len(operations)) # connect, get-state, package version; no mutation.
            self.assertNotIn('PASS ', run.stdout)


if __name__ == '__main__':
    unittest.main()
