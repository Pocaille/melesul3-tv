#!/usr/bin/env python3
"""Tests of evidence refusal/acceptance without ADB, curl, a listening port or a GPU."""
import copy
import importlib.util
import json
from pathlib import Path
import struct
import subprocess
import os
import hashlib
import tempfile
import unittest
import zlib

spec = importlib.util.spec_from_file_location('metrics', Path(__file__).with_name('check-t5-metrics.py'))
metrics = importlib.util.module_from_spec(spec)
spec.loader.exec_module(metrics)


class MetricsTest(unittest.TestCase):
    def samples(self):
        return [{'stats': {'frames': i*60, 'fps': 60., 'meanMs': 1000/60, 'targetFps': 60,
                           'background': 'pixel-tunnel.frag', 'step': '320x180', 'missed': 0,
                           'window': {'missed': 0}}} for i in range(1, 8)]

    def test_accepts_sustained_60fps(self):
        self.assertTrue(metrics.fps(self.samples())[0])

    def test_repeated_stale_snapshot_does_not_count_as_fresh_windows(self):
        self.assertFalse(metrics.fps([self.samples()[0]]*100)[0])

    def test_a_missing_window_between_polls_cannot_hide_total_misses(self):
        samples = self.samples()
        samples[-1]['stats']['missed'] = 1
        self.assertFalse(metrics.fps(samples)[0])

    def test_does_not_relax_the_existing_fps_mean_and_miss_thresholds(self):
        for key,value in [('fps',59.49),('meanMs',17.21),('targetFps',30),('fps',None)]:
            with self.subTest(key=key, value=value):
                samples=self.samples();samples[3]['stats'][key]=value
                self.assertFalse(metrics.fps(samples)[0])
        samples=self.samples();samples[3]['stats']['window']['missed']=1
        self.assertFalse(metrics.fps(samples)[0])

    def test_shader_restart_or_step_change_fails(self):
        for key,value in [('frames',0),('background','other.frag'),('step','640x360')]:
            samples=self.samples();samples[-1]['stats'][key]=value
            self.assertFalse(metrics.fps(samples)[0])

    def test_unavailable_or_video_stats_fail(self):
        self.assertFalse(metrics.fps([{'stats':{}}]*10)[0])

    def latency(self, draw=1100, switch=1200, presentation=1250):
        with tempfile.TemporaryDirectory() as tmp:
            log=Path(tmp)/'log';present=Path(tmp)/'latency'
            log.write_text(f'HTTP settings request: uptimeMs=1000\ntext drawn: viewport=1920x1080 uptimeMs={draw} phrase=test\nHTTP background visible: uptimeMs={switch}\n')
            present.write_text('16666666\n'+(f'0 {presentation*1000000} 0\n' if presentation is not None else ''))
            return metrics.latency(log,present)

    def test_latency_includes_actual_presentation(self):
        passed,evidence=self.latency()
        self.assertTrue(passed);self.assertEqual(250,evidence['windowPresentationMs'])

    def test_drawing_alone_or_missing_presentation_is_not_a_pass(self):
        self.assertFalse(self.latency(presentation=None)[0])
        self.assertFalse(self.latency(presentation=1510)[0])
        self.assertFalse(self.latency(draw=1500,presentation=1510)[0])
        self.assertFalse(self.latency(switch=1600,presentation=1650)[0])

    def test_presentation_before_both_layers_ready_is_not_a_pass(self):
        self.assertFalse(self.latency(presentation=1150)[0])

    def png_bytes(self):
        def chunk(tag,data):
            return struct.pack('>I',len(data))+tag+data+struct.pack('>I',zlib.crc32(tag+data)&0xffffffff)
        return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',1,1,8,6,0,0,0))+chunk(b'IDAT',zlib.compress(b'\0\x20\x40\x60\xff'))+chunk(b'IEND',b'')

    def test_png_checks_full_content_and_crc(self):
        with tempfile.TemporaryDirectory() as tmp:
            file=Path(tmp)/'sample.png';data=self.png_bytes();file.write_bytes(data)
            evidence=metrics.png(file)
            self.assertEqual(1,evidence['width']);self.assertEqual('valid',evidence['crc'])
            for bad in (b'not png',data[:-12],data[:-1],data+b'extra',data[:40]+bytes([data[40]^1])+data[41:]):
                file.write_bytes(bad)
                with self.assertRaises((ValueError,zlib.error,struct.error)):
                    metrics.png(file)

    def test_visual_review_is_never_inferred_from_automatic_checks(self):
        with tempfile.TemporaryDirectory() as tmp:
            file=Path(tmp)/'review.json';file.write_text('{}')
            self.assertEqual(1,metrics.main(['review',str(file)]))
            file.write_text(json.dumps({k:True for k in ['shader-and-text-visible-under-500ms','screenshot-background-and-overlay','identify-address']}))
            self.assertEqual(0,metrics.main(['review',str(file)]))


class RetentionTest(unittest.TestCase):
    def test_no_large_files_counts_paths_not_crlf_and_fails_on_scan_error(self):
        script = Path(__file__).with_name('check-t5.sh').read_text()
        function = script[script.index('check_no_large_files() {'):script.index('\nfinish() {')]
        with tempfile.TemporaryDirectory() as tmp:
            for output, scan, expected in [('', 0, 0), ('\r\n', 0, 0), ('\r', 0, 0), (' \r\n\n', 0, 0),
                                           ('/media/t5-local.mp4\r\n', 0, 1), ('/media/t5-local.mp4', 0, 1),
                                           ('', 1, 1), ('\r\n', 1, 1)]:
                with self.subTest(output=output, scan=scan):
                    env = dict(os.environ, T5_TEST_ROOT=tmp, T5_FIND_OUTPUT=output, T5_FIND_EXIT=str(scan))
                    command = '''OUT="$T5_TEST_ROOT"
R=/unused
PREFIX=t5-local
S() { printf '%s' "$T5_FIND_OUTPUT"; return "$T5_FIND_EXIT"; }
result() { printf '%s\\n' "$*"; return "$1"; }
''' + function + '\ncheck_no_large_files'
                    result = subprocess.run(['bash', '-c', command], env=env, text=True,
                                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=5)
                    self.assertEqual(expected, result.returncode, result.stdout + result.stderr)
                    if not output.strip():
                        self.assertIn('owned files >10 MiB=0', result.stdout)

    def retention(self, corrupt=False):
        script=Path(__file__).with_name('check-t5.sh').read_text()
        function=script[script.index('retain_large_parts() {'):script.index('\nrestore() {')]
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);trash=root/'_to_delete/videos';trash.mkdir(parents=True)
            original=trash/'uuid-t5-local-video.mp4'
            with original.open('wb') as stream:
                for i in range(224):stream.write(bytes(range(256))*256)
            digest=hashlib.sha256(original.read_bytes()).hexdigest()
            binary=root/'bin';binary.mkdir()
            helper=binary/'sha256sum'
            helper.write_text("""#!/usr/bin/env python3
import hashlib,sys,os
path=sys.argv[1] if len(sys.argv)>1 else None
stream=open(path,'rb') if path else sys.stdin.buffer
h=hashlib.sha256()
while True:
 b=stream.read(65536)
 if not b:break
 h.update(b)
print(('bad-checksum' if not path and os.environ.get('T5_CORRUPT')=='1' else h.hexdigest())+'  '+(path or '-'))
""")
            helper.chmod(0o755)
            env=dict(os.environ,T5_TEST_ROOT=str(root),T5_CORRUPT='1' if corrupt else '0',PATH=str(binary)+':'+os.environ['PATH'])
            command='R="$T5_TEST_ROOT"\nOUT="$T5_TEST_ROOT"\nPREFIX=t5-local\nS() { bash -c "$1"; }\n'+function+'\nretain_large_parts "_to_delete/videos/uuid-t5-local-video.mp4"'
            result=subprocess.run(['bash','-c',command],env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=20)
            if corrupt:
                self.assertNotEqual(0,result.returncode)
                self.assertEqual(digest,hashlib.sha256(original.read_bytes()).hexdigest())
            else:
                self.assertEqual(0,result.returncode,result.stderr.decode())
                self.assertEqual(0,original.stat().st_size)
                h=hashlib.sha256();parts=sorted(trash.glob(original.name+'.part-*'))
                self.assertEqual(2,len(parts))
                for part in parts:
                    self.assertLessEqual(part.stat().st_size,8388608)
                    with part.open('rb') as stream:
                        while True:
                            chunk=stream.read(65536)
                            if not chunk:break
                            h.update(chunk)
                self.assertEqual(digest,h.hexdigest())

    def test_retention_preserves_every_byte_in_small_parts(self):
        self.retention()

    def test_bad_part_checksum_never_truncates_the_original(self):
        self.retention(corrupt=True)


if __name__=='__main__':
    unittest.main()
