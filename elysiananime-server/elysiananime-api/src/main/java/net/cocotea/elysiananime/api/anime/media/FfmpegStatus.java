package net.cocotea.elysiananime.api.anime.media;

import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * ffmpeg 供给状态：供前端轮询下载进度。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Data
@Accessors(chain = true)
public class FfmpegStatus implements Serializable {

    @Serial
    private static final long serialVersionUID = 7315280195831462211L;

    /**
     * 配置里是否启用
     */
    private boolean enabled;

    /**
     * 是否正在下载 / 安装
     */
    private boolean running;

    /**
     * 是否已有可用的 ffmpeg
     */
    private boolean ready;

    /**
     * 版本号，例如 7.1.1
     */
    private String version;

    /**
     * ffmpeg 可执行文件路径
     */
    private String path;

    /**
     * 平台标识，例如 windows-x64 / linux-x64
     */
    private String platform;

    /**
     * 下载总字节数，未知时为 0
     */
    private long totalBytes;

    /**
     * 已下载字节数
     */
    private long downloadedBytes;

    /**
     * 当前（或最近一次）下载使用的完整地址，便于前端确认换源是否生效
     */
    private String downloadUrl;

    /**
     * 状态说明，失败时是失败原因
     */
    private String message;
}
