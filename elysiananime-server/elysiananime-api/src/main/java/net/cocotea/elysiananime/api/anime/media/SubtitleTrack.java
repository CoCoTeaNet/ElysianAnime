package net.cocotea.elysiananime.api.anime.media;

import lombok.Data;
import lombok.experimental.Accessors;

/**
 * 一条可从片源里抽出为 WebVTT 的内封字幕轨。
 * <p>
 * {@code index} 是 ffprobe 给的**绝对流索引**（视频 0、音频 1、字幕 2 这样排下来），
 * 抽取时直接用 {@code -map 0:{index}}，不依赖字幕轨在字幕里的相对序号，
 * 这样即便中间夹了 PGS 这类不能转文本的轨也不会错位。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Data
@Accessors(chain = true)
public class SubtitleTrack {

    /**
     * 绝对流索引，前端拿它请求对应的 vtt
     */
    private int index;

    /**
     * ffprobe 的 codec_name，如 subrip / ass / mov_text
     */
    private String codec;

    /**
     * 语言代码，可能是 chi / zho / zh-CN，也可能为空
     */
    private String language;

    /**
     * 轨标题，常见于多语种片源，可能为空
     */
    private String title;

    /**
     * 是否为片源标记的默认轨
     */
    private boolean isDefault;

    /**
     * 前端直接显示的文案：标题 > 语言中文名 > 「字幕 N」
     */
    private String label;
}
