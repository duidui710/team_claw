export function serviceKeyCredential(input: string): string | null {
  const text = input.trim();
  if (!text) return null;

  const token = text.replace(/^Bearer(?:[ \t]+|$)/i, '');
  if (token.length > 256 || !/^[A-Za-z0-9._~+\/-]+=*$/.test(token)) {
    throw new Error('请粘贴上游签发的有效联调 Key。');
  }
  return 'Bearer ' + token;
}
