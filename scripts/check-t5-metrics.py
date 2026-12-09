#!/usr/bin/env python3
"""T5 evidence checks. No sockets, Android libraries, Pillow, or GPU dependencies."""
import json
from pathlib import Path
import struct
import sys
import zlib


def fps(samples):
    """Fresh 60-frame windows only. The fixed T4 60 fps thresholds remain unchanged."""
    windows = {}
    for row in samples:
        stats = row['stats']
        if stats.get('frames') is None:
            continue
        windows[stats['frames']] = stats
    values = list(windows.values())
    good = len(values) >= 5 and all(
        s.get('targetFps') == 60 and s.get('fps') is not None and s['fps'] >= 59.5
        and s.get('meanMs') is not None and 16.0 <= s['meanMs'] <= 17.2
        and s.get('window', {}).get('missed') == 0 for s in values)
    # Totals prove that an unobserved polling window did not hide lost frames or a shader restart.
    if values:
        good = good and values[-1]['frames'] > values[0]['frames']
        good = good and values[-1].get('missed') == values[0].get('missed')
        good = good and all(s.get('background') == values[0].get('background') and s.get('step') == values[0].get('step') for s in values)
    evidence = {'freshWindows': len(values), 'fpsMin': min((s.get('fps') or 0 for s in values), default=0),
                'meanMsMax': max((s.get('meanMs') or 0 for s in values), default=0),
                'missedBefore': values[0].get('missed') if values else None,
                'missedAfter': values[-1].get('missed') if values else None}
    return good, evidence


def png(path):
    """Validate all chunk CRCs, complete zlib image data, and exact image dimensions."""
    raw = Path(path).read_bytes()
    if raw[:8] != b'\x89PNG\r\n\x1a\n':
        raise ValueError('Not a PNG')
    pos = 8
    data = bytearray()
    dimensions = None
    ended = False
    while pos < len(raw):
        if pos + 12 > len(raw):
            raise ValueError('Truncated PNG chunk')
        size = struct.unpack_from('>I', raw, pos)[0]
        tag = raw[pos + 4:pos + 8]
        payload = raw[pos + 8:pos + 8 + size]
        if len(payload) != size or pos + size + 12 > len(raw):
            raise ValueError('Truncated PNG payload')
        crc = struct.unpack_from('>I', raw, pos + 8 + size)[0]
        if zlib.crc32(tag + payload) & 0xffffffff != crc:
            raise ValueError('PNG CRC mismatch')
        if tag == b'IHDR':
            w, h, bits, color, compression, filtering, interlace = struct.unpack('>IIBBBBB', payload)
            dimensions = w, h
            if bits != 8 or color not in (2, 6) or compression or filtering or interlace:
                raise ValueError('Expected noninterlaced RGB/RGBA PNG')
            channels = 4 if color == 6 else 3
        elif tag == b'IDAT':
            data.extend(payload)
        elif tag == b'IEND':
            ended = True
            pos += size + 12
            break
        pos += size + 12
    if not dimensions or not ended or pos != len(raw):
        raise ValueError('Incomplete PNG')
    decoded = zlib.decompress(data)
    if len(decoded) != h * (1 + w * channels):
        raise ValueError('PNG decoded length mismatch')
    if any(decoded[y * (1 + w * channels)] > 4 for y in range(h)):
        raise ValueError('Invalid PNG filter')
    return {'width': w, 'height': h, 'bytes': len(raw), 'crc': 'valid', 'decodedBytes': len(decoded)}


def latency(log, presentation):
    """Same-device monotonic request->actual draw/ready callbacks; no HTTP RTT inference."""
    import re
    text = Path(log).read_text(errors='replace')
    requests = list(map(int, re.findall(r'HTTP settings request: uptimeMs=(\d+)', text)))
    draws = list(map(int, re.findall(r'text drawn: .*?uptimeMs=(\d+)', text)))
    switches = list(map(int, re.findall(r'HTTP background visible: uptimeMs=(\d+)', text)))
    start = requests[-1] if requests else None
    draw = next((t for t in draws if start is not None and t >= start), None)
    switch = next((t for t in switches if start is not None and t >= start), None)
    result = {'requestedAt': start, 'textDrawMs': draw - start if draw is not None else None,
              'backgroundReadyMs': switch - start if switch is not None else None}
    rows = [list(map(int, line.split())) for line in Path(presentation).read_text().splitlines()
            if re.fullmatch(r'\d+\s+\d+\s+\d+', line.strip())]
    ready = max(draw, switch) if draw is not None and switch is not None else None
    presents = [r[1] / 1_000_000 for r in rows if ready is not None and ready * 1_000_000 <= r[1] < (1 << 62)]
    present = min(presents) - start if presents and start is not None else None
    result['windowPresentationMs'] = present
    return start is not None and draw is not None and switch is not None and present is not None and 0 <= draw - start < 500 and 0 <= switch - start < 500 and 0 <= present < 500, result


def main(args):
    mode = args[0]
    if mode == 'fps':
        passed, evidence = fps(json.loads(Path(args[1]).read_text()))
    elif mode == 'png':
        evidence = png(args[1]); passed = evidence['width'] > 0 and evidence['height'] > 0
    elif mode == 'latency':
        passed, evidence = latency(args[1], args[2])
    elif mode == 'review':
        review = json.loads(Path(args[1]).read_text())
        keys = ['shader-and-text-visible-under-500ms', 'screenshot-background-and-overlay', 'identify-address']
        passed = all(review.get(k) is True for k in keys)
        evidence = {k: review.get(k) for k in keys}
    else:
        raise ValueError('Unknown metric: ' + mode)
    print(json.dumps(evidence, ensure_ascii=False, sort_keys=True))
    return 0 if passed else 1


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv[1:]))
    except Exception as exc:
        print('Evidence unavailable: ' + str(exc))
        sys.exit(1)
