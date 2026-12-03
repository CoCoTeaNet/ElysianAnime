import {API_BASE} from "@/utils/axios-util";

/**
 * 封面缺失/加载失败时的占位图（内联 SVG，不会再发第二次请求）。
 * 颜色对齐 tokens.css 的浅色主题，避免出现浏览器默认的破图图标。
 */
export const COVER_FALLBACK = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" width="360" height="480" viewBox="0 0 360 480">' +
    '<rect width="360" height="480" fill="#F2F3F7"/>' +
    '<g fill="none" stroke="#C7CBD6" stroke-width="8" stroke-linecap="round" stroke-linejoin="round">' +
    '<rect x="118" y="150" width="124" height="150" rx="12"/>' +
    '<path d="M148 272l32-42 26 34 20-26 14 34"/>' +
    '</g>' +
    '<circle cx="152" cy="192" r="11" fill="#C7CBD6"/>' +
    '<text x="180" y="352" text-anchor="middle" font-family="PingFang SC,Microsoft YaHei,sans-serif" font-size="22" fill="#9CA3AF">暂无封面</text>' +
    '</svg>'
)}`;

/**
 * 封面接口地址。
 * resName 是磁盘文件名，可能含空格/中文/#，不做编码会把查询串截断，
 * 后端拿到的就是残缺文件名，最终 404。
 */
export const coverUrl = (resName: string | null | undefined, w = 360, h = 480) =>
    `${API_BASE}/anime/opus/cover?resName=${encodeURIComponent(resName || '')}&w=${w}&h=${h}`;
