package net.cocotea.elysiananime.properties;

import lombok.Data;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;

/**
 * ffmpeg 配置：默认不随镜像分发，首次需要时由应用自行下载静态构建。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Data
@Component
public class FfmpegProp {

    /**
     * 是否启用字幕抽取能力；关闭后既不下载也不调用 ffmpeg
     */
    @Inject("${elysiananime.ffmpeg.enabled:true}")
    private boolean enabled;

    /**
     * 手动指定的 ffmpeg 所在目录（或 ffmpeg 可执行文件本身）；留空则使用 home
     */
    @Inject("${elysiananime.ffmpeg.path:}")
    private String path;

    /**
     * 自动下载与解压的存放目录
     */
    @Inject("${elysiananime.ffmpeg.home:./Files/tools/ffmpeg/}")
    private String home;

    /**
     * 下载源，默认 BtbN 的静态构建（Windows / Linux / arm64 都有）
     */
    @Inject("${elysiananime.ffmpeg.download-base:https://github.com/BtbN/FFmpeg-Builds/releases/download/latest}")
    private String downloadBase;

    /**
     * 镜像前缀，例如 https://ghfast.top/ ；配置后作为第二个候选地址重试
     */
    @Inject("${elysiananime.ffmpeg.mirror:}")
    private String mirror;

    /**
     * 兼容链路（转封装 / 转码）产出文件的存放目录
     */
    @Inject("${elysiananime.ffmpeg.transcode-home:./Files/transcode/}")
    private String transcodeHome;

    /**
     * 兼容链路缓存总量上限（GB），超出后按最久未访问淘汰
     */
    @Inject("${elysiananime.ffmpeg.transcode-max-gb:20}")
    private int transcodeMaxGb;

    /**
     * 内封字幕抽成 WebVTT 后的存放目录；文件很小，不做容量上限
     */
    @Inject("${elysiananime.ffmpeg.subtitle-home:./Files/subtitles/}")
    private String subtitleHome;
}
