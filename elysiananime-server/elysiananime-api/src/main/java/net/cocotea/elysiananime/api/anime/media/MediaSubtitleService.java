package net.cocotea.elysiananime.api.anime.media;

import cn.hutool.core.util.StrUtil;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import net.cocotea.elysiananime.api.anime.model.po.AniMedia;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.properties.FfmpegProp;
import org.noear.solon.annotation.Component;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 内封字幕：探测片源里有哪些文本字幕轨，按需抽成 WebVTT 交给 {@code <track>}。
 * <p>
 * 浏览器从不渲染容器内的字幕轨（Chrome 连 {@code textTracks} 都不暴露），
 * 所以「内封字幕能不能看」与容器、编码无关，只能由服务端抽出来变成外挂 vtt。
 * 抽出来的 vtt 与直连 / 兼容两条链路都无关，随便切换链路字幕都还在。
 * <p>
 * 只处理文本字幕（SRT / ASS / mov_text / WebVTT 等）。PGS / VobSub 这类图形字幕
 * 转文本没有意义（ffmpeg 也转不出来），直接跳过，前端也就不会出现对应选项。
 * ASS 抽成 vtt 会丢特效样式（位置、字体、OP/ED 特效），但台词与时间轴完整。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Component
public class MediaSubtitleService {

    private static final Logger log = LoggerFactory.getLogger(MediaSubtitleService.class);

    /**
     * 能被 ffmpeg 转成 WebVTT 的文本字幕编码
     */
    private static final Set<String> TEXT_CODECS = Set.of(
            "subrip", "srt", "ass", "ssa", "mov_text", "webvtt", "text",
            "sami", "microdvd", "mpl2", "realtext", "subviewer", "subviewer1",
            "jacosub", "pjs", "vplayer", "stl", "lrc", "scc", "ttml"
    );

    /**
     * 图形字幕：转文本没有意义，直接跳过
     */
    private static final Set<String> BITMAP_CODECS = Set.of(
            "hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub", "dvb_teletext"
    );

    private static final int PROBE_TIMEOUT_SECONDS = 20;

    private static final long EXTRACT_TIMEOUT_SECONDS = 60;

    private static final int STDERR_KEEP_BYTES = 2048;

    /**
     * 探测结果缓存：key = mediaId-size-mtime，源文件换掉自动失效。
     * 每集只探一次，vtt 请求命中缓存后不再启动 ffprobe。
     */
    private final Map<String, List<SubtitleTrack>> probeCache = new ConcurrentHashMap<>();

    @Inject
    private MediaStreamer mediaStreamer;

    @Inject
    private FfmpegInstaller ffmpegInstaller;

    @Inject
    private FfmpegProp ffmpegProp;

    /**
     * 片源里的文本字幕轨；没有、读不到、ffmpeg 未就绪都返回空列表。
     * <p>
     * 这里不抛异常：拿不到字幕只是少一个功能，不该让整个播放弹窗报错。
     */
    public List<SubtitleTrack> list(AniMedia media) {
        if (media == null || media.getId() == null) {
            return List.of();
        }
        SourceInfo info;
        try {
            info = sourceInfo(media);
        } catch (IOException e) {
            log.debug("探测字幕失败，源文件不可读 mediaId={}: {}", media.getId(), e.getMessage());
            return List.of();
        }
        String key = media.getId() + "-" + info.version();
        List<SubtitleTrack> cached = probeCache.get(key);
        if (cached != null) {
            return cached;
        }
        FfmpegTools tools;
        try {
            tools = ffmpegInstaller.require();
        } catch (BusinessException e) {
            // 没装 ffmpeg 时前端就当没有内封字幕，不再额外提示
            log.debug("探测字幕跳过 mediaId={}: {}", media.getId(), e.getErrorMsg());
            return List.of();
        }
        if (tools.ffprobe() == null) {
            return List.of();
        }
        List<SubtitleTrack> tracks = probe(tools, info.source());
        if (probeCache.size() > 512) {
            probeCache.clear();
        }
        probeCache.put(key, tracks);
        return tracks;
    }

    /**
     * 取出（或现抽）指定字幕轨的 WebVTT 文件
     *
     * @param media       媒体索引行
     * @param streamIndex 绝对流索引，必须来自 {@link #list(AniMedia)}
     */
    public Path vtt(AniMedia media, int streamIndex) throws BusinessException {
        List<SubtitleTrack> tracks = list(media);
        boolean allowed = tracks.stream().anyMatch(track -> track.getIndex() == streamIndex);
        if (!allowed) {
            throw new BusinessException("该片源没有可用的内封字幕");
        }
        SourceInfo info;
        try {
            info = sourceInfo(media);
        } catch (IOException e) {
            throw new BusinessException("源文件不存在或不可读");
        }
        Path target = subtitleHome().resolve(
                media.getId() + "-" + info.version() + "-s" + streamIndex + ".vtt");
        if (isReady(target)) {
            return target;
        }
        extract(media, streamIndex, info.source(), target);
        cleanupOldVersions(media.getId(), streamIndex, target);
        return target;
    }

    private void extract(AniMedia media, int streamIndex, Path source, Path target) throws BusinessException {
        FfmpegTools tools;
        try {
            tools = ffmpegInstaller.require();
        } catch (BusinessException e) {
            throw new BusinessException("ffmpeg 尚未就绪，无法抽取字幕");
        }
        // 并发请求同一轨时用各自临时文件，最后 rename 谁先到算谁
        Path temp = target.resolveSibling(target.getFileName() + "." + Thread.currentThread().getId() + ".part");
        Process process = null;
        try {
            Files.createDirectories(target.getParent());
            Files.deleteIfExists(temp);
            process = new ProcessBuilder(buildCommand(tools.ffmpeg(), source, streamIndex, temp))
                    .redirectErrorStream(false)
                    .start();
            StringBuilder stderr = new StringBuilder();
            Process finalProcess = process;
            Thread reader = new Thread(() -> drainError(finalProcess, stderr), "subtitle-extractor-log");
            reader.setDaemon(true);
            reader.start();
            if (!process.waitFor(EXTRACT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new BusinessException("字幕抽取超时");
            }
            if (process.exitValue() != 0) {
                throw new BusinessException("字幕抽取失败：" + lastLog(stderr));
            }
            if (!Files.isRegularFile(temp) || Files.size(temp) <= 0) {
                throw new BusinessException("该字幕轨没有内容");
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            log.info("字幕抽取完成 mediaId={} stream={} bytes={}", media.getId(), streamIndex, Files.size(target));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("字幕抽取失败 mediaId={} stream={}: {}", media.getId(), streamIndex, e.getMessage());
            throw new BusinessException("字幕抽取失败：" + StrUtil.blankToDefault(e.getMessage(), "未知错误"));
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // 删不掉就留着，下次覆盖
            }
        }
    }

    /**
     * ffmpeg 参数：只取指定字幕流，编码成 WebVTT，写临时文件
     */
    static List<String> buildCommand(Path ffmpeg, Path source, int streamIndex, Path output) {
        List<String> cmd = new ArrayList<>(20);
        cmd.add(ffmpeg.toString());
        cmd.add("-hide_banner");
        cmd.add("-nostdin");
        cmd.add("-y");
        cmd.add("-i");
        cmd.add(source.toString());
        cmd.add("-map");
        cmd.add("0:" + streamIndex);
        cmd.add("-c:s");
        cmd.add("webvtt");
        // 输出是 .part，没有扩展名可依，必须显式指定容器
        cmd.add("-f");
        cmd.add("webvtt");
        cmd.add(output.toString());
        return cmd;
    }

    /**
     * 用 ffprobe 列出片源里的文本字幕轨
     */
    private List<SubtitleTrack> probe(FfmpegTools tools, Path source) {
        Process process = null;
        try {
            process = new ProcessBuilder(
                    tools.ffprobe().toString(),
                    "-v", "error",
                    "-print_format", "json",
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
                return List.of();
            }
            return parseProbe(output.toString());
        } catch (Exception e) {
            log.warn("ffprobe 探测字幕失败 path={}: {}", source, e.getMessage());
            return List.of();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * 解析 ffprobe JSON：保留文本字幕轨，跳过图形字幕
     */
    static List<SubtitleTrack> parseProbe(String json) {
        List<SubtitleTrack> tracks = new ArrayList<>();
        if (StrUtil.isBlank(json)) {
            return tracks;
        }
        try {
            JSONArray streams = JSON.parseObject(json).getJSONArray("streams");
            if (streams == null) {
                return tracks;
            }
            int position = 0;
            for (int i = 0; i < streams.size(); i++) {
                JSONObject stream = streams.getJSONObject(i);
                if (!"subtitle".equals(stream.getString("codec_type"))) {
                    continue;
                }
                String codec = stream.getString("codec_name");
                if (codec == null || BITMAP_CODECS.contains(codec) || !TEXT_CODECS.contains(codec)) {
                    continue;
                }
                position++;
                JSONObject tags = stream.getJSONObject("tags");
                String language = firstNonBlank(
                        tags == null ? null : tags.getString("language"),
                        stream.getString("language"));
                String title = firstNonBlank(
                        tags == null ? null : tags.getString("title"),
                        stream.getString("title"));
                JSONObject disposition = stream.getJSONObject("disposition");
                boolean isDefault = disposition != null && disposition.getIntValue("default") == 1;
                tracks.add(new SubtitleTrack()
                        .setIndex(stream.getIntValue("index"))
                        .setCodec(codec)
                        .setLanguage(language)
                        .setTitle(title)
                        .setDefault(isDefault)
                        .setLabel(label(title, language, position)));
            }
        } catch (Exception e) {
            log.warn("解析 ffprobe 字幕信息失败: {}", e.getMessage());
            return new ArrayList<>();
        }
        return tracks;
    }

    /**
     * 优先用轨标题（多语种片源常写「简体中文」），其次语言中文名，最后按序号
     */
    static String label(String title, String language, int position) {
        if (StrUtil.isNotBlank(title)) {
            return title.trim();
        }
        String byLanguage = languageLabel(language);
        if (byLanguage != null) {
            return byLanguage;
        }
        return "字幕 " + position;
    }

    /**
     * ISO 639 语言码转中文名；认不出来就原样返回，至少比「字幕 1」有用
     */
    static String languageLabel(String language) {
        if (StrUtil.isBlank(language)) {
            return null;
        }
        String key = language.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (key) {
            case "zh", "chi", "zho", "cmn", "zh-cn", "zh-hans" -> "简体中文";
            case "zh-tw", "zh-hk", "zh-hant" -> "繁体中文";
            case "ja", "jpn" -> "日语";
            case "en", "eng" -> "英语";
            case "ko", "kor" -> "韩语";
            case "fr", "fre", "fra" -> "法语";
            case "de", "ger", "deu" -> "德语";
            case "es", "spa" -> "西班牙语";
            case "ru", "rus" -> "俄语";
            case "pt", "por" -> "葡萄牙语";
            case "it", "ita" -> "意大利语";
            case "th", "tha" -> "泰语";
            case "vi", "vie" -> "越南语";
            case "ar", "ara" -> "阿拉伯语";
            case "ms", "may", "msa" -> "马来语";
            case "id", "ind" -> "印尼语";
            case "und" -> null;
            default -> language.trim();
        };
    }

    private SourceInfo sourceInfo(AniMedia media) throws IOException {
        Path source = mediaStreamer.resolveMediaPath(media.getFilePath());
        if (source == null) {
            throw new FileNotFoundException("源文件不存在或不在资源目录内");
        }
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        return new SourceInfo(source, size + "-" + mtime);
    }

    private Path subtitleHome() {
        return Paths.get(StrUtil.blankToDefault(ffmpegProp.getSubtitleHome(), "./Files/subtitles/"));
    }

    /**
     * 同一集同一轨只留最新一份，源文件换了之后旧 vtt 不会一直堆着
     */
    private void cleanupOldVersions(BigInteger mediaId, int streamIndex, Path keep) {
        Path parent = keep.getParent();
        if (parent == null) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent, mediaId + "-*-s" + streamIndex + ".vtt")) {
            for (Path path : stream) {
                if (!path.equals(keep)) {
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException e) {
            log.debug("清理旧字幕失败 mediaId={}: {}", mediaId, e.getMessage());
        }
    }

    private static boolean isReady(Path path) {
        try {
            return path != null && Files.isRegularFile(path) && Files.size(path) > 0;
        } catch (IOException e) {
            return false;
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
            return "未知错误";
        }
        int from = Math.max(0, text.length() - 300);
        return text.substring(from).replace('\n', ' ');
    }

    private static String firstNonBlank(String first, String second) {
        if (StrUtil.isNotBlank(first)) {
            return first.trim();
        }
        return StrUtil.isNotBlank(second) ? second.trim() : null;
    }

    /**
     * 源文件与缓存版本标识
     */
    private record SourceInfo(Path source, String version) {
    }
}
