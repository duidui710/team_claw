"""Meter fixed interface contracts using terminal responses and captured request facts."""
import base64
import json
import math

from .usage import MAX_RESPONSE_BYTES, MAX_TOKENS, SSE_FRAME_END

FIXED = {
    'OPENAI_RESPONSES', 'OPENAI_EMBEDDINGS', 'VLLM_RERANK', 'COHERE_RERANK',
    'OPENAI_TRANSCRIPTIONS', 'OPENAI_SPEECH', 'OPENAI_IMAGE_GENERATION',
    'OPENAI_IMAGE_EDIT', 'OPENAI_REALTIME',
}


def body(parts, location):
    sections = [p['part'] for p in parts if p['part']['location'] == location]
    if not sections or sum(len(p['dataBase64']) for p in sections) > (MAX_RESPONSE_BYTES * 4 // 3 + 4096):
        return b'', ''
    return (b''.join(base64.b64decode(p['dataBase64'], validate=True) for p in sections), sections[0]['mediaType'])


def object_value(raw):
    result = json.loads(raw) if raw else {}
    return result if isinstance(result, dict) else {}


def response_event(raw):
    start = 0
    response = {}
    for index, end in enumerate(SSE_FRAME_END.finditer(raw)):
        if index >= 10000:
            return {}
        payload = b'\n'.join(line[5:].lstrip(b' ') for line in raw[start:end.start()].splitlines()
                             if line.startswith(b'data:'))
        start = end.end()
        if payload and payload.strip() != b'[DONE]':
            event = object_value(payload)
            if event.get('type') == 'response.completed' and isinstance(event.get('response'), dict):
                response = event['response']
    return response


def websocket_messages(raw):
    """Return complete plain WebSocket text messages from the response capture."""
    offset = 0
    message = None
    while offset + 2 <= len(raw):
        flags, payload = raw[offset:offset+2]
        offset += 2
        opcode = flags & 15
        if flags & 0x70 or payload & 128:
            return
        if payload in (126, 127):
            size = 2 if payload == 126 else 8
            if offset + size > len(raw):
                return
            payload = int.from_bytes(raw[offset:offset+size], 'big')
            offset += size
        end = offset + payload
        if end > len(raw):
            return
        if opcode == 1:
            message = bytearray(raw[offset:end])
        elif opcode == 0 and message is not None:
            message.extend(raw[offset:end])
        if flags & 128 and opcode in (0, 1) and message is not None:
            yield object_value(bytes(message))
            message = None
        offset = end


def count(value):
    return value if type(value) is int and 0 <= value <= MAX_TOKENS else None


def token_triplet(usage, *, embedding=False):
    if not isinstance(usage, dict):
        return None
    input_count = count(usage.get('input_tokens', usage.get('prompt_tokens')))
    output_count = 0 if embedding else count(usage.get('output_tokens', usage.get('completion_tokens')))
    total = count(usage.get('total_tokens'))
    if None not in (input_count, output_count) and (total is None or input_count + output_count == total):
        total = input_count + output_count
        if total <= MAX_TOKENS:
            return input_count, output_count, total
    return None


def realtime(raw, metrics):
    responses = {}
    events = 0
    for event in websocket_messages(raw):
        events += 1
        if event.get('type') == 'response.done' and isinstance(event.get('response'), dict):
            item = event['response']
            if isinstance(item.get('id'), str) and item.get('status') == 'completed':
                responses[item['id']] = token_triplet(item.get('usage'))
    metrics.update(responseEvents=events, completedResponses=len(responses))
    if responses and all(x is not None for x in responses.values()):
        totals = tuple(sum(column) for column in zip(*responses.values()))
        if all(x <= MAX_TOKENS for x in totals):
            return totals
    return None


def extract(protocol, parts, final, location):
    metrics = {'requests': 1}
    result = dict(state='MEASURED', protocol='INTERFACE_USAGE_V1', extractorVersion=1,
                  interfaceProtocol=protocol, measurements=metrics,
                  inputTokens=None, outputTokens=None, totalTokens=None)
    for key in ('requestBytes', 'responseBytes', 'durationMs'):
        if count(final.get(key)) is not None:
            metrics[key] = final[key]
    try:
        if final['status'] != 'SUCCEEDED' or final.get('gap'):
            return result
        raw, media = body(parts, location)
        if not raw and location == 'RESPONSE_UPSTREAM':
            raw, media = body(parts, 'RESPONSE_CLIENT')
        if protocol == 'OPENAI_REALTIME':
            if raw:
                tokens = realtime(raw, metrics)
            else:
                tokens = None
            metrics['connections'] = 1
        else:
            response = (response_event(raw) if media == 'text/event-stream' else object_value(raw)
                        if media == 'application/json' or media.endswith('+json') else {})
            usage = response.get('usage')
            tokens = token_triplet(usage, embedding=protocol == 'OPENAI_EMBEDDINGS')
            if protocol == 'OPENAI_EMBEDDINGS' and isinstance(response.get('data'), list):
                vectors = response['data']
                metrics['vectors'] = len(vectors)
                dimensions = {len(v['embedding']) for v in vectors if isinstance(v, dict) and isinstance(v.get('embedding'), list)}
                if len(dimensions) == 1 and all(isinstance(v, dict) and isinstance(v.get('embedding'), list) for v in vectors):
                    metrics['dimensions'] = dimensions.pop()
            if protocol in ('VLLM_RERANK', 'COHERE_RERANK'):
                if isinstance(response.get('results'), list):
                    metrics['rankedDocuments'] = len(response['results'])
                if isinstance(usage, dict) and count(usage.get('total_tokens')) is not None and tokens is None:
                    metrics['reportedTokens'] = usage['total_tokens']
                meta = response.get('meta')
                billed = meta.get('billed_units') if isinstance(meta, dict) else None
                if isinstance(billed, dict) and count(billed.get('search_units')) is not None:
                    metrics['searchUnits'] = billed['search_units']
            if protocol == 'OPENAI_TRANSCRIPTIONS' and isinstance(usage, dict) and usage.get('type') == 'duration':
                seconds = usage.get('seconds')
                if type(seconds) in (int, float) and math.isfinite(seconds) and 0 <= seconds <= MAX_TOKENS // 1000:
                    metrics['audioMs'] = round(seconds * 1000)
            if protocol == 'OPENAI_SPEECH':
                incoming, request_media = body(parts, 'REQUEST_CLIENT')
                if request_media == 'application/json' and isinstance(value := object_value(incoming).get('input'), str):
                    metrics['characters'] = len(value)
            if protocol in ('OPENAI_IMAGE_GENERATION', 'OPENAI_IMAGE_EDIT') and isinstance(response.get('data'), list):
                metrics['images'] = len(response['data'])
        if tokens:
            result.update(zip(('inputTokens','outputTokens','totalTokens'),tokens))
    except (ValueError, TypeError, OverflowError, RecursionError):
        pass
    return result
