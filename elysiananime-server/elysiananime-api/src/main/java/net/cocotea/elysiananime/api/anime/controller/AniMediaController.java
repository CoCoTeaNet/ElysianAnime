package net.cocotea.elysiananime.api.anime.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import cn.dev33.satoken.stp.StpUtil;
import net.cocotea.elysiananime.api.anime.media.FfmpegInstaller;
import net.cocotea.elysiananime.api.anime.media.FfmpegStatus;
import net.cocotea.elysiananime.api.anime.media.MediaScanStatus;
import net.cocotea.elysiananime.api.anime.media.MediaScanner;
import net.cocotea.elysiananime.api.anime.media.MediaStreamer;
import net.cocotea.elysiananime.api.anime.media.MediaSubtitleService;
import net.cocotea.elysiananime.api.anime.media.MediaTranscodeService;
import net.cocotea.elysiananime.api.anime.media.SubtitleTrack;
import net.cocotea.elysiananime.api.anime.media.TranscodeStatus;
import net.cocotea.elysiananime.api.anime.model.po.AniMedia;
import net.cocotea.elysiananime.common.model.ApiResult;
import net.cocotea.elysiananime.common.model.BusinessException;
import org.noear.solon.annotation.Controller;
import org.noear.solon.annotation.Get;
import org.noear.solon.annotation.Inject;
import org.noear.solon.annotation.Mapping;
import org.noear.solon.annotation.Param;
import org.noear.solon.annotation.Path;
import org.noear.solon.annotation.Post;
import org.noear.solon.core.handle.Context;
import org.noear.solon.core.handle.MethodType;
import org.sagacity.sqltoy.dao.LightDao;
import org.sagacity.sqltoy.solon.annotation.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigInteger;
import java.util.List;

/**
 * 媒体接口：扫描与流式播放。
 * <p>
 * 播放接口不能依赖拦截器：`AppFilter` 会把所有异常渲染成 HTTP 200 + JSON，
 * `&lt;video&gt;` 收到 200 的一段 JSON 只会表现为"解码失败"。所以 `/anime/media/**`
 * 从 `sra-admin.excludes` 放行后，这里自己校验登录、自己写 401/404/416/500。
 *
 * @author CoCoTea
 * @since 3.1.0
 */
@Controller
@Mapping("/anime/media")
public class AniMediaController {

    private static final Logger log = LoggerFactory.getLogger(AniMediaController.class);

    @Inject
    private MediaScanner mediaScanner;

    @Inject
    private MediaStreamer mediaStreamer;

    @Inject
    private FfmpegInstaller ffmpegInstaller;

    @Inject
    private MediaTranscodeService mediaTranscodeService;

    @Inject
    private MediaSubtitleService mediaSubtitleService;

    @Db
    private LightDao lightDao;

    /**
     * 触发全量扫描（管理员）
     */
    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Post
    @Mapping("/scan")
    public ApiResult<MediaScanStatus> scan() {
        mediaScanner.scanAllAsync(MediaScanner.SOURCE_SCAN);
        return ApiResult.ok(mediaScanner.getStatus());
    }

    /**
     * 触发单部扫描（管理员）
     */
    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Post
    @Mapping("/scan/{opusId}")
    public ApiResult<MediaScanStatus> scanOpus(@Path("opusId") BigInteger opusId) {
        mediaScanner.scanOpusAsync(opusId, MediaScanner.SOURCE_SCAN);
        return ApiResult.ok(mediaScanner.getStatus());
    }

    /**
     * 扫描状态（登录即可）
     */
    @Get
    @Mapping("/scan/status")
    public ApiResult<MediaScanStatus> scanStatus() {
        return ApiResult.ok(mediaScanner.getStatus());
    }

    /**
     * ffmpeg 供给状态（登录即可）：没装、下载中、已就绪都从这里读
     */
    @Get
    @Mapping("/tools/ffmpeg")
    public ApiResult<FfmpegStatus> ffmpegStatus() {
        if (!StpUtil.isLogin()) {
            return new ApiResult<>(401, null, "未登录");
        }
        return ApiResult.ok(ffmpegInstaller.status());
    }

    /**
     * 触发下载 ffmpeg（管理员）：异步执行，进度用上面的状态接口轮询。
     * <p>
     * {@code url} 为空时用配置里的 download-base / mirror；传了就用传入地址，
     * 方便在拉不动 GitHub 的机器上换镜像（例如加速前缀）。
     */
    @Post
    @Mapping("/tools/ffmpeg")
    public ApiResult<FfmpegStatus> downloadFfmpeg(@Param(value = "url", required = false) String url) {
        if (!StpUtil.isLogin()) {
            return new ApiResult<>(401, null, "未登录");
        }
        if (!StpUtil.hasRole("role:super:admin") && !StpUtil.hasRole("role:simple:admin")) {
            return new ApiResult<>(403, null, "没有权限");
        }
        try {
            return ApiResult.ok(ffmpegInstaller.ensureAsync(url));
        } catch (BusinessException e) {
            return new ApiResult<>(500, null, e.getErrorMsg());
        }
    }

    /**
     * 媒体流：Range / 206 / HEAD / 416；鉴权走 Sa-Token cookie
     */
    @Mapping(value = "/{mediaId}/stream", method = {MethodType.GET, MethodType.HEAD})
    public void stream(@Path("mediaId") BigInteger mediaId, Context ctx) throws IOException {
        // 这个路由被拦截器放行，必须在这里自校验；失败直接写状态码，不抛异常
        try {
            StpUtil.checkLogin();
        } catch (Exception e) {
            mediaStreamer.writeError(ctx, 401, "未登录");
            return;
        }
        AniMedia media;
        try {
            media = lightDao.loadById(AniMedia.class, mediaId);
        } catch (Exception e) {
            log.error("读取媒体失败 mediaId={}", mediaId, e);
            mediaStreamer.writeError(ctx, 500, "读取媒体失败");
            return;
        }
        if (media == null || (media.getIsDeleted() != null && media.getIsDeleted() == 1)) {
            mediaStreamer.writeError(ctx, 404, "资源不存在");
            return;
        }
        mediaStreamer.stream(media, ctx);
    }

    /**
     * 触发兼容链路（转封装 / 转码），幂等：已就绪直接返回，正在转返回进度
     */
    @Post
    @Mapping("/{mediaId}/transcode")
    public ApiResult<TranscodeStatus> transcode(@Path("mediaId") BigInteger mediaId) {
        if (!StpUtil.isLogin()) {
            return new ApiResult<>(401, null, "未登录");
        }
        AniMedia media = loadMedia(mediaId);
        if (media == null) {
            return new ApiResult<>(404, null, "资源不存在");
        }
        try {
            return ApiResult.ok(mediaTranscodeService.prepare(media));
        } catch (BusinessException e) {
            return new ApiResult<>(500, null, e.getErrorMsg());
        }
    }

    /**
     * 兼容链路准备进度（登录即可），前端按 state 轮询
     */
    @Get
    @Mapping("/{mediaId}/transcode/status")
    public ApiResult<TranscodeStatus> transcodeStatus(@Path("mediaId") BigInteger mediaId) {
        if (!StpUtil.isLogin()) {
            return new ApiResult<>(401, null, "未登录");
        }
        AniMedia media = loadMedia(mediaId);
        if (media == null) {
            return new ApiResult<>(404, null, "资源不存在");
        }
        return ApiResult.ok(mediaTranscodeService.status(media));
    }

    /**
     * 兼容版本输出：与直连一样支持 Range / 206 / HEAD / 416
     */
    @Mapping(value = "/{mediaId}/transcode/stream", method = {MethodType.GET, MethodType.HEAD})
    public void transcodeStream(@Path("mediaId") BigInteger mediaId, Context ctx) throws IOException {
        try {
            StpUtil.checkLogin();
        } catch (Exception e) {
            mediaStreamer.writeError(ctx, 401, "未登录");
            return;
        }
        AniMedia media = loadMedia(mediaId);
        if (media == null) {
            mediaStreamer.writeError(ctx, 404, "资源不存在");
            return;
        }
        java.nio.file.Path cached = mediaTranscodeService.cachedFile(media);
        if (cached == null) {
            // 前端按 409 判定「还没准备好」，不要当成文件缺失
            mediaStreamer.writeError(ctx, 409, "兼容版本正在准备");
            return;
        }
        // 播放不会改文件时间，这里显式记一次，容量淘汰时按最近使用优先保留
        mediaTranscodeService.markAccessed(cached);
        mediaStreamer.streamCache(cached, ctx);
    }

    /**
     * 内封字幕轨列表（登录即可）：没有内封字幕返回空数组，不是错误
     */
    @Get
    @Mapping("/{mediaId}/subtitles")
    public ApiResult<List<SubtitleTrack>> subtitles(@Path("mediaId") BigInteger mediaId) {
        if (!StpUtil.isLogin()) {
            return new ApiResult<>(401, null, "未登录");
        }
        AniMedia media = loadMedia(mediaId);
        if (media == null) {
            return new ApiResult<>(404, null, "资源不存在");
        }
        return ApiResult.ok(mediaSubtitleService.list(media));
    }

    /**
     * 指定字幕轨的 WebVTT：给 {@code <track src>} 直接请求，鉴权靠 cookie
     */
    @Mapping(value = "/{mediaId}/subtitle/{streamIndex}", method = {MethodType.GET, MethodType.HEAD})
    public void subtitle(@Path("mediaId") BigInteger mediaId, @Path("streamIndex") String streamIndex, Context ctx)
            throws IOException {
        try {
            StpUtil.checkLogin();
        } catch (Exception e) {
            mediaStreamer.writeError(ctx, 401, "未登录");
            return;
        }
        AniMedia media = loadMedia(mediaId);
        if (media == null) {
            mediaStreamer.writeError(ctx, 404, "资源不存在");
            return;
        }
        int index;
        try {
            index = Integer.parseInt(streamIndex);
        } catch (NumberFormatException e) {
            mediaStreamer.writeError(ctx, 400, "字幕轨参数错误");
            return;
        }
        try {
            java.nio.file.Path vtt = mediaSubtitleService.vtt(media, index);
            mediaStreamer.streamText(vtt, "text/vtt; charset=utf-8", ctx);
        } catch (BusinessException e) {
            // 没有这条轨（含图形字幕、抽取失败）统一按不存在处理
            mediaStreamer.writeError(ctx, 404, e.getErrorMsg());
        } catch (Exception e) {
            log.error("字幕输出失败 mediaId={} stream={}", mediaId, index, e);
            mediaStreamer.writeError(ctx, 500, "字幕抽取失败");
        }
    }

    /**
     * 读媒体索引行；不存在或已软删返回 null
     */
    private AniMedia loadMedia(BigInteger mediaId) {
        try {
            AniMedia media = lightDao.loadById(AniMedia.class, mediaId);
            if (media == null || (media.getIsDeleted() != null && media.getIsDeleted() == 1)) {
                return null;
            }
            return media;
        } catch (Exception e) {
            log.error("读取媒体失败 mediaId={}", mediaId, e);
            return null;
        }
    }
}
