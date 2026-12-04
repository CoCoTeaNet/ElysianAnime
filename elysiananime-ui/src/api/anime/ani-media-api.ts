import {request, post, get} from '@/utils/axios-util';

/**
 * 触发单部作品的媒体扫描
 */
export function scanOpus(opusId: string) {
    return request(`anime/media/scan/${opusId}`, {}, post);
}

/**
 * 触发全量扫描
 */
export function scanAll() {
    return request('anime/media/scan', {}, post);
}

/**
 * 扫描状态
 */
export function scanStatus() {
    return request('anime/media/scan/status', {}, get);
}

/** 兼容链路（转封装 / 转码）的准备状态 */
export interface TranscodeStatus {
    mediaId: string;
    /** IDLE / RUNNING / READY / FAILED */
    state: 'IDLE' | 'RUNNING' | 'READY' | 'FAILED';
    /** 0~100 */
    progress: number;
    message: string;
    url: string;
    /** 视频轨是否原样复制 */
    videoCopy: boolean;
    audioCopy: boolean;
    cachedBytes: number;
    durationSec: number;
}

/**
 * 触发兼容版本准备：幂等，已就绪直接返回，正在转返回进度
 */
export function prepareTranscode(mediaId: string) {
    return request(`anime/media/${mediaId}/transcode`, {}, post);
}

/**
 * 轮询兼容版本准备进度
 */
export function transcodeStatus(mediaId: string) {
    return request(`anime/media/${mediaId}/transcode/status`, {}, get);
}

/** 一条内封字幕轨（服务端已过滤掉 PGS 这类图形字幕） */
export interface SubtitleTrack {
    /** 绝对流索引，请求 vtt 时原样带回 */
    index: number;
    codec: string;
    /** ISO 639 语言码，可能是 chi / zh-CN，也可能为空 */
    language?: string;
    title?: string;
    /** 片源标记的默认轨 */
    default: boolean;
    /** 直接显示的文案：轨标题 > 语言中文名 > 「字幕 N」 */
    label: string;
}

/**
 * 片源内封字幕轨列表：没有内封字幕时返回空数组
 */
export function subtitleTracks(mediaId: string) {
    return request(`anime/media/${mediaId}/subtitles`, {}, get);
}
