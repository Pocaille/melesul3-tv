#!/usr/bin/env python3
"""Foreground transfer+poll driver. Owns, waits for and reaps every curl child; no detached jobs."""
import argparse
import json
from pathlib import Path
import signal
import subprocess
import time

from importlib.util import spec_from_file_location, module_from_spec
_spec = spec_from_file_location('metrics', Path(__file__).with_name('check-t5-metrics.py'))
metrics = module_from_spec(_spec)
_spec.loader.exec_module(metrics)


def run(args):
    out = Path(args.out)
    samples = []
    cmd = ['curl', '--silent', '--show-error', '--connect-timeout', '3', '--max-time', '240',
           '--config', args.auth, '--output', str(out / 'transfer-response.json'), '--write-out', '%{http_code}',
           '--limit-rate', '4M', '-F', f'file=@{args.video};filename={args.name}', args.base + '/api/upload/videos']
    process = None
    before = poll(args, '/api/stats')
    started = time.monotonic()
    try:
        process = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        while process.poll() is None:
            state_start = time.monotonic()
            state = poll(args, '/api/state')
            stats = poll(args, '/api/stats')
            samples.append({'at': time.monotonic() - started, 'stateMs': (time.monotonic() - state_start) * 1000,
                            'background': state['state'].get('background'), 'stats': stats})
            if time.monotonic() - started > 250:
                raise TimeoutError('Transfer exceeded foreground deadline')
            time.sleep(.2)
        code, error = process.communicate(timeout=5)
        after = poll(args, '/api/stats')
        (out / 'transfer-samples.json').write_text(json.dumps(samples, indent=2))
        (out / 'transfer-stderr.txt').write_bytes(error)
        passed, evidence = metrics.fps(samples)
        stable = before.get('background') == after.get('background') and before.get('step') == after.get('step')
        stable = stable and before.get('missed') is not None and before['missed'] == after.get('missed')
        stable = stable and after.get('frames', 0) > before.get('frames', 0)
        evidence.update({'http': code.decode(), 'curlExit': process.returncode, 'samples': len(samples),
                         'seconds': round(time.monotonic() - started, 2), 'bytes': Path(args.video).stat().st_size,
                         'stateMsMax': round(max((s['stateMs'] for s in samples), default=0), 1),
                         'totalMissedBefore': before.get('missed'), 'totalMissedAfter': after.get('missed')})
        print(json.dumps(evidence, sort_keys=True))
        return 0 if process.returncode == 0 and code == b'201' and passed and stable else 1
    finally:
        if process is not None and process.poll() is None:
            process.terminate()
            try:
                process.communicate(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill(); process.communicate(timeout=5)


def poll(args, path):
    result = subprocess.run(['curl', '--silent', '--show-error', '--fail', '--connect-timeout', '3', '--max-time', '5',
                             '--config', args.auth, args.base + path], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=7)
    if result.returncode:
        raise RuntimeError('Polling failed: curl exit ' + str(result.returncode))
    return json.loads(result.stdout)


def interrupted(signum, frame):
    raise KeyboardInterrupt('Foreground check interrupted')


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, interrupted)
    parser = argparse.ArgumentParser()
    for flag in ('base', 'auth', 'out', 'video', 'name'):
        parser.add_argument('--' + flag, required=True)
    try:
        raise SystemExit(run(parser.parse_args()))
    except (Exception, KeyboardInterrupt) as exc:
        print('Transfer evidence unavailable: ' + str(exc))
        raise SystemExit(1)
