import { httpGetText } from '../net/http.js';
import { parseJavCode } from '../types.js';

export interface SubtitleItem {
  id: string;
  name: string;
  lang: string;
  url: string;
}

/**
 * 字幕搜索与 SRT → WebVTT 转换（对齐 ios-reauth 迅雷字幕库接口）
 */
export async function searchSubtitles(queryOrTitle: string): Promise<SubtitleItem[]> {
  const code = parseJavCode(queryOrTitle) || queryOrTitle.trim();
  if (!code) return [];

  try {
    const apiUrl = `https://api-shoulei-ssl.xunlei.com/oracle/subtitle?name=${encodeURIComponent(code)}`;
    const raw = await httpGetText(apiUrl, { timeoutMs: 8000 });
    const parsed = JSON.parse(raw);
    const list: any[] = Array.isArray(parsed?.data) ? parsed.data : [];

    return list
      .filter((item) => item && typeof item.url === 'string' && item.url.startsWith('http'))
      .slice(0, 10)
      .map((item, idx) => ({
        id: item.gcid || `${code}-${idx}`,
        name: item.name || `${code} 字幕 ${idx + 1}`,
        lang: Array.isArray(item.languages) && item.languages[0] ? item.languages[0] : '中文',
        url: item.url,
      }));
  } catch {
    return [];
  }
}

/** 将 SRT 字幕文本转换为浏览器原生 <track> 支持的 WebVTT 格式 */
export function convertSrtToVtt(input: string): string {
  const cleaned = input.replace(/^\uFEFF/, '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
  if (cleaned.trimStart().startsWith('WEBVTT')) {
    return cleaned;
  }
  const vttBody = cleaned.replace(
    /(\d{2}:\d{2}:\d{2}),(\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2}),(\d{3})/g,
    '$1.$2 --> $3.$4',
  );
  return `WEBVTT\n\n${vttBody}`;
}
