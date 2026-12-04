package net.cocotea.elysiananime.api.anime.media;

import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigInteger;

/**
 * 兼容链路（转封装 / 转码）的准备工作状态。
 * <p>
 * 状态只有四种：{@code IDLE} 没准备过、{@code RUNNING} 正在转、{@code READY} 可以播、
 * {@code FAILED} 失败。前端按 state 决定是继续轮询、切播放器还是回退直连。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Data
@Accessors(chain = true)
public class TranscodeStatus {

    /**
     * 尚未准备
     */
    public static final String IDLE = "IDLE";
    /**
     * 正在转封装 / 转码
     */
    public static final String RUNNING = "RUNNING";
    /**
     * 已就绪，可直接播放
     */
    public static final String READY = "READY";
    /**
     * 失败，message 里是原因
     */
    public static final String FAILED = "FAILED";

    private BigInteger mediaId;

    private String state = IDLE;

    /**
     * 0~100，仅 RUNNING 有意义
     */
    private int progress;

    private String message;

    /**
     * 就绪后的播放地址（相对 API 根路径）
     */
    private String url;

    /**
     * 视频是否原样复制（true 表示没有重新编码，画质无损）
     */
    private boolean videoCopy;

    private boolean audioCopy;

    private long cachedBytes;

    /**
     * 源片时长（秒），前端可用来显示剩余等待时间
     */
    private double durationSec;

    public boolean isReady() {
        return READY.equals(state);
    }
}
