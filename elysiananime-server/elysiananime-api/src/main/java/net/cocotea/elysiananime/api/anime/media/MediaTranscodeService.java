package net.cocotea.elysiananime.api.anime.media;

import cn.hutool.core.util.StrUtil;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import net.cocotea.elysiananime.api.anime.model.po.AniMedia;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.properties.FfmpegProp;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Destroy;
import org.noear.solon.annotation.Init;
import org.noear.solon.annotation.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 兼容链路：把浏览器放不了（MKV 容器、HEVC/AV1 编码、AC3/DTS 音轨）的片源
 * 用 ffmpeg 转成标准 MP4，落到缓存目录后按普通 Range 请求播放。
 * <p>
 * 为什么不是边转边播：fMP4 管道流拿不到总时长、拖动只能重启管道，播放器进度条会残废。
 * 先转完再播可以复用现有的 {@link MediaStreamer}（206/416 全都现成），
 * 也能让同一集第二次打开秒开。代价是首次要多等几秒到几分钟，由前端显示进度。
 * <p>
 * 视频能直接 copy 就不重编码：MKV(H.264) 是最常见的场景，copy 只受磁盘 IO 限制；
 * 只有编码真的不兼容（HEVC / 10bit / AV1）才走 libx264。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Component
public class MediaTranscodeService {

    private static final Logger log = LoggerFactory.getLogger(MediaTranscodeService.class);

    /**
     * 同时最多转几集：转码是重 CPU 操作，开太多会把播放请求一起拖慢
     */
    private static final int MAX_CONCURRENCY = 2;

    /**
     * 单集转码超时，避免异常进程常驻
     */
    private static final long JOB_TIMEOUT_HOURS = 3;

    private static final int PROBE_TIMEOUT_SECONDS = 20;

    private static final int STDERR_KEEP_BYTES = 4096;

    /**
     * 残留 {@code .part} 的保留时长：超过这个时间的临时文件肯定是上次异常中断（容器重启 / 进程被 kill）留下的，
     * 这类文件既不会被容量统计命中（只扫 mp4），也不会被自动删除，必须显式清理
     */
    private static final long STALE_PART_MILLIS = TimeUnit.HOURS.toMillis(1);

    /**
     * 近期生成的文件不参与淘汰：用户刚打开、正在看的那一集不能被删掉
     */
    private static final long RECENT_PROTECT_MILLIS = TimeUnit.MINUTES.toMillis(30);

    private final Map<BigInteger, Job> jobs = new ConcurrentHashMap<>();

    private final ExecutorService workers = Executors.newFixedThreadPool(MAX_CONCURRENCY, runnable -> {
        Thread thread = new Thread(runnable, "media-transcoder");
        thread.setDaemon(true);
        return thread;
    });

    @Inject
    private MediaStreamer mediaStreamer;

    @Inject
    private FfmpegInstaller ffmpegInstaller;

    @Inject
    private FfmpegProp ffmpegProp;

    @Init
    public void init() {
        // 启动先扫一遍：上次异常退出留下的 .part 不进容量统计，只能在这里清
        cleanupStaleParts();
    }

    @Destroy
    public void destroy() {
        workers.shutdownNow();
        jobs.values().forEach(Job::kill);
    }

    /**
     * 记录一次访问时间。播放只读文件不会改 mtime，容量淘汰按 mtime 排序时
     * 常看的旧缓存会被误判成「最久未用」，这里显式 touch 一下，让淘汰顺序接近 LRU。
     *
     * @param cached 已就绪的缓存文件
     */
    public void markAccessed(Path cached) {
        if (cached == null) {
            return;
        }
        try {
            Files.setLastModifiedTime(cached, FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException e) {
            // touch 失败只影响淘汰顺序，不影响播放
            log.debug("更新兼容缓存访问时间失败 {}: {}", cached.getFileName(), e.getMessage());
        }
    }

    /**
     * 查询当前状态；源文件不可读或没准备过时返回 {@link TranscodeStatus#IDLE}
     */
    public TranscodeStatus status(AniMedia media) {
        if (media == null || media.getId() == null) {
            return new TranscodeStatus().setState(TranscodeStatus.FAILED).setMessage("资源不存在");
        }
        Path cached;
        try {
            cached = cacheFile(media);
        } catch (IOException e) {
            return new TranscodeStatus().setMediaId(media.getId())
                    .setState(TranscodeStatus.FAILED)
                    .setMessage("源文件不存在或不可读");
        }
        if (isReady(cached)) {
            return readyStatus(media, cached);
        }
        Job job = jobs.get(media.getId());
        if (job != null) {
            return job.snapshot();
        }
        return new TranscodeStatus().setMediaId(media.getId())
                .setState(TranscodeStatus.IDLE)
                .setMessage("尚未准备兼容版本");
    }

    /**
     * 触发准备（幂等）：已就绪直接返回，正在转返回当前进度，失败过则重试
     */
    public TranscodeStatus prepare(AniMedia media) throws BusinessException {
        if (media == null || media.getId() == null) {
            throw new BusinessException("资源不存在");
        }
        Path cached;
        try {
            cached = cacheFile(media);
        } catch (IOException e) {
            throw new BusinessException("源文件不存在或不可读");
        }
        if (isReady(cached)) {
            return readyStatus(media, cached);
        }
        Job running = jobs.get(media.getId());
        if (running != null && !running.finished.get()) {
            return running.snapshot();
        }
        // ffmpeg 没装时抛 BusinessException，前端据此提示去下载
        FfmpegTools tools = ffmpegInstaller.require();

        Job job = new Job(media.getId());
        job.status.setMediaId(media.getId())
                .setState(TranscodeStatus.RUNNING)
                .setProgress(0)
                .setMessage("准备中");
        jobs.put(media.getId(), job);
        try {
            workers.execute(() -> run(job, media, cached, tools));
        } catch (RuntimeException e) {
            jobs.remove(media.getId(), job);
            throw new BusinessException("启动转码任务失败：" + e.getMessage());
        }
        return job.snapshot();
    }

    /**
     * 就绪后的缓存文件；未就绪返回 null
     */
    public Path cachedFile(AniMedia media) {
        try {
            Path cached = cacheFile(media);
            return isReady(cached) ? cached : null;
        } catch (IOException e) {
            return null;
        }
    }

    private void run(Job job, AniMedia media, Path target, FfmpegTools tools) {
        Path temp = target.resolveSibling(target.getFileName() + ".part");
        StringBuilder stderr = new StringBuilder();
        boolean moved = false;
        try {
            Files.createDirectories(target.getParent());
            // 每次转码前顺带清一次残留临时文件：长时间运行的进程不会重启，只靠 @Init 清不干净
            cleanupStaleParts();
            Files.deleteIfExists(temp);
            Path source = mediaStreamer.resolveMediaPath(media.getFilePath());
            if (source == null) {
                throw new IOException("源文件不存在或不在资源目录内");
            }
            Probe probe = probe(tools, source);
            boolean copyVideo = probe.copyVideo();
            boolean copyAudio = probe.copyAudio();
            job.status.setDurationSec(probe.durationSec())
                    .setVideoCopy(copyVideo)
                    .setAudioCopy(copyAudio)
                    .setMessage(copyVideo ? "正在转封装" : "正在转码");
            log.info("兼容链路开始 mediaId={} copyVideo={} copyAudio={} duration={}s",
                    media.getId(), copyVideo, copyAudio, probe.durationSec());

            Process process = new ProcessBuilder(buildCommand(tools.ffmpeg(), source.toString(), temp, probe))
                    .redirectErrorStream(false)
                    .start();
            job.attach(process);
            Thread stderrReader = new Thread(() -> drainError(process, stderr), "media-transcoder-log");
            stderrReader.setDaemon(true);
            stderrReader.start();

            readProgress(process, job.status, probe.durationSec());
            if (!process.waitFor(JOB_TIMEOUT_HOURS, TimeUnit.HOURS)) {
                process.destroyForcibly();
                throw new IOException("转码超时");
            }
            int exit = process.exitValue();
            if (exit != 0) {
                throw new IOException("ffmpeg 退出码 " + exit + lastLog(stderr));
            }
            job.status.setProgress(100);
            long produced = Files.size(temp);
            long maxBytes = maxBytes();
            // 单集就比上限大时不能落盘：落盘后会被淘汰逻辑当场删掉，前端拿到 READY 再播就是 409
            if (produced > maxBytes) {
                throw new IOException("单集转码后 " + humanSize(produced) + " 超过缓存上限 "
                        + ffmpegProp.getTranscodeMaxGb() + "GB，请调大 elysiananime.ffmpeg.transcode-max-gb");
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            job.status.setState(TranscodeStatus.READY)
                    .setProgress(100)
                    .setCachedBytes(Files.size(target))
                    .setMessage("兼容版本已就绪");
            log.info("兼容链路完成 mediaId={} size={} copyVideo={}", media.getId(), Files.size(target), copyVideo);
            cleanupOldVersions(media.getId(), target);
            cleanupByCapacity(target);
        } catch (Exception e) {
            log.warn("兼容链路失败 mediaId={}: {}", media.getId(), e.getMessage());
            job.status.setState(TranscodeStatus.FAILED)
                    .setMessage("转换失败：" + StrUtil.blankToDefault(e.getMessage(), "未知错误"));
        } finally {
            job.finished.set(true);
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 删不掉就留着，下次准备时会覆盖
                }
            }
        }
    }

    /**
     * 用 ffprobe 探一次编码；没有 ffprobe 时按「全部重编码」处理，宁可慢也要能播
     */
    private Probe probe(FfmpegTools tools, Path source) {
        if (tools.ffprobe() == null) {
            return Probe.UNKNOWN;
        }
        Process process = null;
        try {
            process = new ProcessBuilder(
                    tools.ffprobe().toString(),
                    "-v", "error",
                    "-print_format", "json",
                    "-show_format",
                    "-show_streams",
                    source.toString())
                    .redirectErrorStream(true)
                    .start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line);
                }
            }
            if (!process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Probe.UNKNOWN;
            }
            return parseProbe(output.toString());
        } catch (Exception e) {
            log.warn("ffprobe 探测失败 path={}: {}", source, e.getMessage());
            return Probe.UNKNOWN;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * 解析 ffprobe JSON：取首条有效视频流、首条音频流与总时长
     */
    static Probe parseProbe(String json) {
        if (StrUtil.isBlank(json)) {
            return Probe.UNKNOWN;
        }
        try {
            JSONObject root = JSON.parseObject(json);
            JSONObject format = root.getJSONObject("format");
            double duration = format == null ? 0 : format.getDoubleValue("duration");
            JSONArray streams = root.getJSONArray("streams");
            String videoCodec = null;
            String pixFmt = null;
            String audioCodec = null;
            if (streams != null) {
                for (int i = 0; i < streams.size(); i++) {
                    JSONObject stream = streams.getJSONObject(i);
                    String type = stream.getString("codec_type");
                    if ("video".equals(type) && videoCodec == null) {
                        String codec = stream.getString("codec_name");
                        // 封面图是 attached_pic，不能当成视频轨
                        if ("mjpeg".equals(codec) || "png".equals(codec)) {
                            continue;
                        }
                        videoCodec = codec;
                        pixFmt = stream.getString("pix_fmt");
                    } else if ("audio".equals(type) && audioCodec == null) {
                        audioCodec = stream.getString("codec_name");
                    }
                }
            }
            return new Probe(videoCodec, pixFmt, audioCodec, duration);
        } catch (Exception e) {
            return Probe.UNKNOWN;
        }
    }

    /**
     * ffmpeg 参数：能 copy 就 copy，不能就 H.264 + AAC；同时输出机器可读进度
     */
    static List<String> buildCommand(Path ffmpeg, String source, Path output, Probe probe) {
        List<String> cmd = new ArrayList<>(32);
        cmd.add(ffmpeg.toString());
        cmd.add("-hide_banner");
        cmd.add("-nostdin");
        cmd.add("-y");
        cmd.add("-i");
        cmd.add(source);
        // 只要正片画面和首条音轨，字幕/附件不进 MP4（浏览器对 mov_text 支持很差）
        cmd.add("-map");
        cmd.add("0:v:0");
        cmd.add("-map");
        cmd.add("0:a:0?");
        cmd.add("-sn");
        cmd.add("-dn");
        cmd.add("-map_metadata");
        cmd.add("-1");
        if (probe.copyVideo()) {
            cmd.add("-c:v");
            cmd.add("copy");
        } else {
            cmd.add("-c:v");
            cmd.add("libx264");
            cmd.add("-preset");
            cmd.add("veryfast");
            cmd.add("-crf");
            cmd.add("21");
            cmd.add("-pix_fmt");
            cmd.add("yuv420p");
            cmd.add("-profile:v");
            cmd.add("high");
        }
        if (probe.copyAudio()) {
            cmd.add("-c:a");
            cmd.add("copy");
        } else {
            cmd.add("-c:a");
            cmd.add("aac");
            cmd.add("-b:a");
            cmd.add("192k");
            cmd.add("-ac");
            cmd.add("2");
        }
        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add("-max_muxing_queue_size");
        cmd.add("2048");
        // 输出先写 .part 再改名，没有 .mp4 后缀，必须显式指定容器
        cmd.add("-f");
        cmd.add("mp4");
        cmd.add("-progress");
        cmd.add("pipe:1");
        cmd.add("-nostats");
        cmd.add(output.toString());
        return cmd;
    }

    /**
     * 逐行读 {@code -progress} 输出更新百分比
     */
    private void readProgress(Process process, TranscodeStatus status, double durationSec) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq);
                String value = line.substring(eq + 1);
                if ("out_time_us".equals(key) && durationSec > 0) {
                    try {
                        double seconds = Long.parseLong(value.trim()) / 1_000_000d;
                        int percent = (int) Math.floor(seconds / durationSec * 100);
                        status.setProgress(Math.max(1, Math.min(99, percent)));
                    } catch (NumberFormatException ignored) {
                        // ffmpeg 偶尔给 N/A，忽略这一行
                    }
                } else if ("progress".equals(key) && "end".equals(value.trim())) {
                    status.setProgress(99);
                }
            }
        }
    }

    private static void drainError(Process process, StringBuilder sink) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (sink) {
                    sink.append(line).append('\n');
                    if (sink.length() > STDERR_KEEP_BYTES) {
                        sink.delete(0, sink.length() - STDERR_KEEP_BYTES);
                    }
                }
            }
        } catch (IOException ignored) {
            // 进程结束时流会关闭，属正常
        }
    }

    private static String lastLog(StringBuilder sink) {
        String text;
        synchronized (sink) {
            text = sink.toString().trim();
        }
        if (text.isEmpty()) {
            return "";
        }
        int from = Math.max(0, text.length() - 500);
        return "：" + text.substring(from).replace('\n', ' ');
    }

    /**
     * 缓存文件名带上体积与修改时间：源文件被替换后自动失效，不需要额外的表
     */
    private Path cacheFile(AniMedia media) throws IOException {
        Path source = mediaStreamer.resolveMediaPath(media.getFilePath());
        if (source == null) {
            throw new FileNotFoundException("资源不存在");
        }
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        return transcodeHome().resolve(media.getId() + "-" + size + "-" + mtime + ".mp4");
    }

    private Path transcodeHome() {
        return Paths.get(StrUtil.blankToDefault(ffmpegProp.getTranscodeHome(), "./Files/transcode/"));
    }

    private static boolean isReady(Path path) {
        try {
            return path != null && Files.isRegularFile(path) && Files.size(path) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    private TranscodeStatus readyStatus(AniMedia media, Path cached) {
        long bytes = 0;
        try {
            bytes = Files.size(cached);
        } catch (IOException ignored) {
            // 刚被清理掉，下面按 0 返回，前端会重新 prepare
        }
        return new TranscodeStatus()
                .setMediaId(media.getId())
                .setState(TranscodeStatus.READY)
                .setProgress(100)
                .setMessage("兼容版本已就绪")
                .setUrl("/anime/media/" + media.getId() + "/transcode/stream")
                .setCachedBytes(bytes);
    }

    /**
     * 同一集只保留最新一份，避免源文件换了之后磁盘越堆越多
     */
    private void cleanupOldVersions(BigInteger mediaId, Path keep) {
        Path parent = keep.getParent();
        if (parent == null) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent, mediaId + "-*.mp4")) {
            for (Path path : stream) {
                if (!path.equals(keep)) {
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException e) {
            log.warn("清理旧兼容版本失败 mediaId={}: {}", mediaId, e.getMessage());
        }
    }

    /**
     * 清理异常中断留下的 {@code .part}。
     * <p>
     * 这类文件既不在容量统计里（只扫 mp4），也不会被淘汰逻辑删除，是缓存目录唯一会无限累积的东西。
     * 只删 1 小时前的：正在写的临时文件 mtime 是新的，不会被误删。
     */
    void cleanupStaleParts() {
        cleanupStaleParts(transcodeHome(), System.currentTimeMillis(), STALE_PART_MILLIS);
    }

    /**
     * 包级可见供单测直接指定目录与时间窗
     */
    void cleanupStaleParts(Path home, long now, long staleMillis) {
        if (home == null || !Files.isDirectory(home)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(home, "*.part")) {
            for (Path path : stream) {
                try {
                    long age = now - Files.getLastModifiedTime(path).toMillis();
                    if (age > staleMillis) {
                        Files.deleteIfExists(path);
                        log.info("清理残留临时文件 {} age={}m", path.getFileName(), age / 60000);
                    }
                } catch (IOException e) {
                    log.debug("清理临时文件失败 {}: {}", path.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("扫描残留临时文件失败: {}", e.getMessage());
        }
    }

    /**
     * 缓存总量上限（字节）
     */
    private long maxBytes() {
        return Math.max(1, ffmpegProp.getTranscodeMaxGb()) * 1024L * 1024L * 1024L;
    }

    /**
     * 缓存总量超过上限时淘汰。
     *
     * @param keep 本次刚产出的文件，任何情况下都不删
     */
    private void cleanupByCapacity(Path keep) {
        cleanupByCapacity(keep, maxBytes());
    }

    /**
     * 包级可见供单测直接传小上限，避免造 GB 级文件
     */
    void cleanupByCapacity(Path keep, long maxBytes) {
        Path home = transcodeHome();
        if (!Files.isDirectory(home)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        long total = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(home)) {
            for (Path path : stream) {
                String name = path.getFileName().toString();
                // 正在写的 .part 也计入占用，否则峰值会跑到上限之上；
                // 但它不参与淘汰——删除正在写的文件会让 ffmpeg 直接报错
                if (!name.endsWith(".mp4") && !name.endsWith(".mp4.part")) {
                    continue;
                }
                files.add(path);
                total += Files.size(path);
            }
        } catch (IOException e) {
            log.warn("统计兼容缓存失败: {}", e.getMessage());
            return;
        }
        if (total <= maxBytes) {
            return;
        }
        files.sort(Comparator.comparingLong(MediaTranscodeService::lastModified));
        long now = System.currentTimeMillis();
        for (Path path : files) {
            if (total <= maxBytes) {
                break;
            }
            String name = path.getFileName().toString();
            if (name.endsWith(".part")) {
                continue;
            }
            // 刚产出的、以及近期访问过的（markAccessed 会刷新 mtime）都保留
            if (path.equals(keep) || now - lastModified(path) < RECENT_PROTECT_MILLIS) {
                continue;
            }
            try {
                long size = Files.size(path);
                Files.deleteIfExists(path);
                total -= size;
                log.info("兼容缓存超限，淘汰 {}", name);
            } catch (IOException e) {
                // Windows 上正在播放的文件删不掉，跳过即可
                log.debug("淘汰失败 {}: {}", name, e.getMessage());
            }
        }
        if (total > maxBytes) {
            log.debug("兼容缓存仍超上限 {}MB，等下次转码继续淘汰", (total - maxBytes) / 1024 / 1024);
        }
    }

    private static String humanSize(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(java.util.Locale.ROOT, "%.1fGB", bytes / 1024d / 1024d / 1024d);
        }
        return String.format(java.util.Locale.ROOT, "%.0fMB", bytes / 1024d / 1024d);
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * ffprobe 探测结果
     */
    record Probe(String videoCodec, String pixFmt, String audioCodec, double durationSec) {

        static final Probe UNKNOWN = new Probe(null, null, null, 0);

        /**
         * H.264 8bit 4:2:0 是浏览器通吃组合，可以直接复制视频轨
         */
        boolean copyVideo() {
            return "h264".equals(videoCodec)
                    && ("yuv420p".equals(pixFmt) || "yuvj420p".equals(pixFmt));
        }

        /**
         * AAC / MP3 可以原样进 MP4；AC3、DTS、FLAC、Opus 一律转 AAC
         */
        boolean copyAudio() {
            return "aac".equals(audioCodec) || "mp3".equals(audioCodec);
        }
    }

    /**
     * 单个转码任务：状态对外只读，finished 用于区分「在跑」和「已结束」
     */
    private static final class Job {

        private final BigInteger mediaId;

        private final TranscodeStatus status = new TranscodeStatus();

        private final AtomicBoolean finished = new AtomicBoolean(false);

        private volatile Process process;

        private Job(BigInteger mediaId) {
            this.mediaId = mediaId;
        }

        private TranscodeStatus snapshot() {
            TranscodeStatus copy = new TranscodeStatus()
                    .setMediaId(mediaId)
                    .setState(status.getState())
                    .setProgress(status.getProgress())
                    .setMessage(status.getMessage())
                    .setUrl(status.getUrl())
                    .setVideoCopy(status.isVideoCopy())
                    .setAudioCopy(status.isAudioCopy())
                    .setCachedBytes(status.getCachedBytes())
                    .setDurationSec(status.getDurationSec());
            return copy;
        }

        private void attach(Process process) {
            this.process = process;
        }

        private void kill() {
            Process current = process;
            if (current != null && current.isAlive()) {
                current.destroyForcibly();
            }
        }
    }
}
