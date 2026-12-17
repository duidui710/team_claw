"""Version 1 immutable upstream-usage extraction; delivery worker only."""
from bisect import bisect_left
import json
import re

MAX_RESPONSE_BYTES = 2 * 1024 * 1024
MAX_TOKENS = 9_000_000_000_000_000
SSE_FRAME_END = re.compile(br'(?:\r\n|\n|\r(?!\n)){2}')

def stream_output_timing(parts, duration_ms):
    """Measure client-side SSE output on the gateway clock, in the delivery worker."""
    offsets, timestamps = [], []
    size = 0
    for content, received_ms in parts:
        if type(received_ms) is not int or not 0 <= received_ms <= duration_ms:
            return {}
        if timestamps and received_ms < timestamps[-1]:
            return {}
        size += len(content)
        if size > MAX_RESPONSE_BYTES:
            return {}
        offsets.append(size)
        timestamps.append(received_ms)
    raw = b''.join(content for content, _ in parts)
    first = last = None
    complete = False
    start = 0
    try:
        for index, boundary in enumerate(SSE_FRAME_END.finditer(raw)):
            if index >= 10000:
                return {}
            frame = raw[start:boundary.start()]
            start = boundary.end()
            payload = b'\n'.join(line[5:].lstrip(b' ') for line in frame.splitlines() if line.startswith(b'data:'))
            if not payload:
                continue
            if payload.strip() == b'[DONE]':
                complete = True
                break
            body = json.loads(payload)
            if not isinstance(body, dict) or body.get('error'):
                return {}
            kind = body.get('type')
            if kind in ('response.output_text.delta','response.refusal.delta') and body.get('delta'):
                last = timestamps[bisect_left(offsets, start)]
                if first is None:
                    first = last
            if kind == 'response.completed':
                complete = True
            choices = body.get('choices')
            if not isinstance(choices, list):
                continue
            for choice in choices:
                if not isinstance(choice, dict):
                    continue
                complete = complete or bool(choice.get('finish_reason'))
                delta = choice.get('delta')
                if isinstance(delta, dict) and any(isinstance(delta.get(key), str) and delta[key]
                                                   for key in ('content', 'refusal', 'reasoning_content', 'reasoning')):
                    last = timestamps[bisect_left(offsets, start)]
                    if first is None:
                        first = last
    except (ValueError, RecursionError):
        return {}
    if first is None:
        return {}
    result = {'firstOutputMs': first}
    if complete and last > first:
        result['outputSpanMs'] = last - first
    return result

def snapshot(value):
    if not isinstance(value, dict):
        return None
    keys = ('prompt_tokens', 'completion_tokens', 'total_tokens')
    counts = [value.get(k) for k in keys]
    if any(type(n) is not int or not 0 <= n <= MAX_TOKENS for n in counts):
        return None
    return counts if counts[0] + counts[1] == counts[2] else None

def extract(parts, version=1, *, location='RESPONSE_CLIENT'):
    """Only explicit profile callers may invoke; no body ever enters diagnostics."""
    result = {'state': 'PENDING_USAGE', 'protocol': 'OPENAI_CHAT_V1',
              'extractorVersion': 1, 'inputTokens': None, 'outputTokens': None, 'totalTokens': None}
    if version not in (1, 2):
        raise ValueError('Unsupported usage extractor version')
    if version == 2:
        result.update(protocol='OPENAI_CHAT_V2', extractorVersion=2, cacheState='UNKNOWN',
                      cachedInputTokens=None, uncachedInputTokens=None)
    if location not in ('RESPONSE_CLIENT','RESPONSE_UPSTREAM'):
        raise ValueError('Unsupported usage view')
    selected = [p for p in parts if p['part']['location'] == location]
    import base64
    if sum(len(p['part']['dataBase64']) for p in selected) > ((MAX_RESPONSE_BYTES + 2) // 3) * 4:
        return result
    try:
        raw = b''.join(base64.b64decode(p['part']['dataBase64'], validate=True) for p in selected)
        if len(raw) > MAX_RESPONSE_BYTES or not selected:
            return result
        media = selected[0]['part']['mediaType']
        text = raw.decode('utf-8')
        counts = None
        selected_usage = None
        if media == 'application/json':
            body = json.loads(text)
            if isinstance(body, dict):
                selected_usage = body.get('usage')
                counts = snapshot(selected_usage)
        elif media == 'text/event-stream':
            # Parse complete SSE frames only. Cancellation may leave an incomplete tail.
            frames = text.replace('\r\n', '\n').split('\n\n')[:-1]
            if len(frames) > 10000:
                return result
            for frame in frames:
                payload = '\n'.join(line[5:].lstrip(' ') for line in frame.split('\n') if line.startswith('data:'))
                if not payload or payload == '[DONE]':
                    continue
                body = json.loads(payload)
                if isinstance(body, dict) and 'usage' in body and body['usage'] is not None:
                    # Invalid later snapshots invalidate the fact; never sum cumulative snapshots.
                    selected_usage = body['usage']
                    counts = snapshot(selected_usage)
        if counts is not None:
            result.update(state='MEASURED', inputTokens=counts[0], outputTokens=counts[1], totalTokens=counts[2])
            if version == 2:
                details = selected_usage.get('prompt_tokens_details')
                cached = details.get('cached_tokens') if isinstance(details, dict) else None
                if type(cached) is int and 0 <= cached <= counts[0]:
                    result.update(cacheState='MEASURED', cachedInputTokens=cached,
                                  uncachedInputTokens=counts[0] - cached)
    except (ValueError, TypeError, RecursionError):
        pass
    return result
