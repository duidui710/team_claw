import { reportedChatUsage, type TokenUsage } from './callPerformance';

const DISPLAY_LIMIT = 2 * 1024 * 1024;

async function decodeBody(response: Response, onText: (text: string, receivedAt: number) => void) {
  const reader = response.body?.getReader();
  if (!reader) return;
  const decoder = new TextDecoder();
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      const receivedAt = performance.now();
      onText(decoder.decode(value, { stream: true }), receivedAt);
    }
    onText(decoder.decode(), performance.now());
  } catch (error) {
    await reader.cancel().catch(() => {});
    throw error;
  } finally {
    reader.releaseLock();
  }
}

type Message = { content?: string; refusal?: string; reasoning_content?: string; reasoning?: string };
type Reply = { error?: unknown; usage?: unknown; choices?: { index?: number; message?: Message; delta?: Message; finish_reason?: string | null }[];
  type?: string; delta?: string; response?: Reply; output?: { content?: { type: string; text?: string; refusal?: string }[] }[] };

function parseReply(text: string): Reply {
  let value: Reply;
  try {
    value = JSON.parse(text);
  } catch {
    throw new Error('模型返回了无法读取的回复。');
  }
  if (!value || typeof value !== 'object') throw new Error('模型返回了无法读取的回复。');
  if (value.error) throw new Error('模型返回错误，请查看本次调用记录。');
  return value;
}

export async function readModelTrialReply(response: Response, onAnswer: (text: string, receivedAt?: number) => void, onThinking: (text: string) => void,
  onUsage?: (usage: TokenUsage | undefined) => void, onOutput?: (receivedAt: number) => void) {
  let length = 0;
  let answered = false;
  function append(message?: Message, receivedAt?: number) {
    const reasoning = message?.reasoning_content || message?.reasoning;
    const text = message?.content || message?.refusal;
    const answerSize = typeof text === 'string' ? text.length : 0;
    const reasoningSize = typeof reasoning === 'string' ? reasoning.length : 0;
    if (!answerSize && !reasoningSize) return;
    length += answerSize + reasoningSize;
    if (length > DISPLAY_LIMIT) throw new Error('回复过长，请在调用记录中查看原文。');
    if (receivedAt !== undefined) onOutput?.(receivedAt);
    if (typeof reasoning === 'string' && reasoning) onThinking(reasoning);
    if (typeof text === 'string' && text) {
      answered = true;
      onAnswer(text, receivedAt);
    }
  }
  function primaryChoice(reply: Reply) {
    return Array.isArray(reply.choices) ? reply.choices.find(choice => choice && (choice.index ?? 0) === 0) : undefined;
  }
  function measure(reply: Reply) {
    if (reply.usage != null) {
      const usage=reply.usage as Record<string,unknown>;
      onUsage?.(reportedChatUsage(typeof usage==='object'&&'input_tokens' in usage ? {
        prompt_tokens:usage.input_tokens,completion_tokens:usage.output_tokens,total_tokens:usage.total_tokens,
        prompt_tokens_details:usage.input_tokens_details,completion_tokens_details:usage.output_tokens_details,
      } : reply.usage));
    }
    return primaryChoice(reply);
  }

  if (/^text\/event-stream(?:;|$)/i.test(response.headers.get('content-type') || '')) {
    let partial = '';
    let lastCR = false;
    let finished = false;
    let data: string[] = [];
    let eventLength = 0;
    function event(receivedAt: number) {
      if (!data.length) return;
      const value = data.join('\n');
      data = [];
      eventLength = 0;
      if (value.trim() === '[DONE]') {
        finished = true;
        return;
      }
      const reply=parseReply(value);
      if(reply.type==='response.output_text.delta'||reply.type==='response.refusal.delta')
        append({content:reply.delta},receivedAt);
      if(reply.type==='error'||reply.type==='response.failed')
        throw new Error('模型返回错误，请查看本次调用记录。');
      if(reply.type==='response.completed'){
        if(reply.response)measure(reply.response);
        finished=true;
      }
      const choice = measure(reply);
      append(choice?.delta, receivedAt);
      if (choice?.finish_reason) finished = true;
    }
    await decodeBody(response, (chunk, receivedAt) => {
      if (!chunk) return;
      if (lastCR && chunk.startsWith('\n')) chunk = chunk.slice(1);
      lastCR = chunk.endsWith('\r');
      const lines = (partial + chunk).split(/\r\n|\r|\n/);
      partial = lines.pop()!;
      if (partial.length > DISPLAY_LIMIT) throw new Error('回复事件过长，请查看本次调用记录。');
      for (const line of lines) {
        if (!line) event(receivedAt);
        else if (line.startsWith('data:')) {
          eventLength += line.length;
          if (eventLength > DISPLAY_LIMIT) throw new Error('回复事件过长，请查看本次调用记录。');
          data.push(line.slice(5).replace(/^ /, ''));
        }
      }
    });
    if (!finished) throw new Error('回复在生成完成前中断，已保留收到的内容。');
  } else {
    let text = '';
    await decodeBody(response, chunk => {
      text += chunk;
      if (text.length > DISPLAY_LIMIT) throw new Error('回答过长，请在调用记录中查看原文。');
    });
    const reply=parseReply(text);
    append(measure(reply)?.message);
    for(const item of Array.isArray(reply.output)?reply.output:[])for(const part of Array.isArray(item?.content)?item.content:[]){
      if(part.type==='output_text'||part.type==='refusal')append({content:part.text,refusal:part.refusal});
    }
  }
  if (!answered) throw new Error('模型未返回最终回答。');
}
