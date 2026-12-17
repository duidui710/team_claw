export const websitePolicies: Record<string, { title: string; scope: string }> = {
  'cache-control': { title: '静态资源缓存', scope: '所选网页入口中匹配后缀的文件。' },
  'frontend-gray': { title: '网页灰度', scope: '所选网页入口中符合灰度条件的访问者。' },
  'bot-detect': { title: '爬虫防护', scope: '命中客户端标识的网页访问请求。' },
};
