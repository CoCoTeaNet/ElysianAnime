package net.cocotea.elysiananime.api.anime.media;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.properties.FfmpegProp;
import net.cocotea.elysiananime.properties.ProxyProp;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Destroy;
import org.noear.solon.annotation.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ffmpeg 供给层：优先用配置目录下的静态构建，其次用系统 PATH 里的 ffmpeg，都没有才下载。
 * <p>
 * 查找顺序见 {@link #peek()}：{@code elysiananime.ffmpeg.path} → {@code ffmpeg.home/bin} → 系统 PATH。
 * 镜像里装了 ffmpeg 包时直接命中 PATH，部署后就是「已就绪」，不用再下 100MB；
 * 没装的环境（比如 Windows 本地跑）首次需要时下载静态构建并缓存到
 * {@code elysiananime.ffmpeg.home}，只解压一次，之后不产生任何网络请求。
 * <p>
 * 下载在单线程池里跑，状态由 {@link #status()} 暴露，前端轮询拿进度；失败不抛到调用方，
 * 而是写进 message，避免一次网络抖动把播放链路带崩。
 *
 * @author CoCoTea
 * @since 3.4.0
 */
@Component
public class FfmpegInstaller {

    private static final Logger log = LoggerFactory.getLogger(FfmpegInstaller.class);

    /**
     * 下载超时：静态包 80~120MB，给足 10 分钟
     */
    private static final int DOWNLOAD_TIMEOUT_MS = 10 * 60 * 1000;

    /**
     * 小于这个体积基本可以判定下到的是错误页
     */
    private static final long MIN_ARCHIVE_BYTES = 1024L * 1024L;

    /**
     * 探测版本号的超时
     */
    private static final int VERSION_TIMEOUT_SECONDS = 10;

    private final AtomicBoolean running = new AtomicBoolean(false);

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "ffmpeg-installer");
        thread.setDaemon(true);
        return thread;
    });

    @Inject
    private FfmpegProp ffmpegProp;

    @Inject
    private ProxyProp proxyProp;

    private volatile FfmpegStatus status = new FfmpegStatus()
            .setEnabled(true)
            .setRunning(false)
            .setReady(false)
            .setMessage("尚未检测");

    /**
     * 已就绪的工具缓存，避免每个请求都去 stat / 起进程
     */
    private volatile FfmpegTools cachedTools;

    /**
     * 本次下载使用的自定义地址；null 表示走配置里的 download-base / mirror。
     * 每次触发下载都会重新赋值，避免上一次的自定义地址残留。
     */
    private volatile String overrideUrl;

    @Destroy
    public void destroy() {
        worker.shutdownNow();
    }

    /**
     * 只探测已安装的 ffmpeg，不触发下载
     */
    public Optional<FfmpegTools> peek() {
        if (!ffmpegProp.isEnabled()) {
            return Optional.empty();
        }
        FfmpegTools cached = cachedTools;
        if (cached != null && Files.isRegularFile(cached.ffmpeg())) {
            return Optional.of(cached);
        }
        cachedTools = null;
        boolean windows = isWindows();
        Path ffmpeg;
        Path ffprobe;
        String manual = ffmpegProp.getPath();
        if (StrUtil.isNotBlank(manual)) {
            Path manualPath = Paths.get(manual.trim());
            if (Files.isRegularFile(manualPath)) {
                ffmpeg = manualPath;
                ffprobe = manualPath.resolveSibling(executableName("ffprobe", windows));
            } else {
                ffmpeg = manualPath.resolve(executableName("ffmpeg", windows));
                ffprobe = manualPath.resolve(executableName("ffprobe", windows));
            }
        } else {
            Path binDir = Paths.get(StrUtil.blankToDefault(ffmpegProp.getHome(), "./Files/tools/ffmpeg/")).resolve("bin");
            ffmpeg = binDir.resolve(executableName("ffmpeg", windows));
            ffprobe = binDir.resolve(executableName("ffprobe", windows));
        }
        if (!Files.isRegularFile(ffmpeg)) {
            // 配置目录下没有时退到系统 PATH：Dockerfile 里 apk add ffmpeg 就走这条路，
            // 宿主机用包管理器装过也一样，省掉一次上百 MB 的下载
            Path onPath = findOnPath(executableName("ffmpeg", windows));
            if (onPath == null) {
                return Optional.empty();
            }
            ffmpeg = onPath;
            Path siblingProbe = onPath.resolveSibling(executableName("ffprobe", windows));
            ffprobe = Files.isRegularFile(siblingProbe)
                    ? siblingProbe
                    : findOnPath(executableName("ffprobe", windows));
        }
        // ffprobe 缺失时仍然可用：抽字幕只需要 ffmpeg，probe 是可选增强
        FfmpegTools tools = new FfmpegTools(ffmpeg, ffprobe != null && Files.isRegularFile(ffprobe) ? ffprobe : null, null);
        cachedTools = tools;
        return Optional.of(tools);
    }

    /**
     * 需要 ffmpeg 时调用：没装就报错，交给前端提示去下载；不会在这里阻塞等待下载完成
     */
    public FfmpegTools require() throws BusinessException {
        if (!ffmpegProp.isEnabled()) {
            throw new BusinessException("字幕抽取功能未启用");
        }
        Optional<FfmpegTools> tools = peek();
        if (tools.isPresent()) {
            return tools.get();
        }
        if (platformId() == null) {
            throw new BusinessException("当前平台不支持自动下载 ffmpeg，请通过 elysiananime.ffmpeg.path 手动指定");
        }
        throw new BusinessException(running.get() ? "ffmpeg 正在下载，请稍后再试" : "ffmpeg 尚未就绪，请先在设置里下载");
    }

    /**
     * 当前状态；已就绪时顺手补一次版本号（只探测一次）
     */
    public FfmpegStatus status() {
        FfmpegStatus current = status;
        if (!ffmpegProp.isEnabled()) {
            return new FfmpegStatus().setEnabled(false).setRunning(false).setReady(false).setMessage("未启用");
        }
        Optional<FfmpegTools> tools = peek();
        if (tools.isEmpty()) {
            // 下载中或刚失败时保留实时状态：失败原因不能被「尚未下载」覆盖掉
            if (current.isRunning() || (current.getMessage() != null && current.getMessage().startsWith("下载失败"))) {
                return current.setEnabled(true).setPlatform(platformId());
            }
            return new FfmpegStatus()
                    .setEnabled(true)
                    .setRunning(false)
                    .setReady(false)
                    .setPlatform(platformId())
                    .setDownloadUrl(current.getDownloadUrl())
                    .setMessage("尚未下载");
        }
        FfmpegTools ready = tools.get();
        String version = ready.version();
        if (version == null) {
            version = probeVersion(ready.ffmpeg());
            if (version != null) {
                ready = new FfmpegTools(ready.ffmpeg(), ready.ffprobe(), version);
                cachedTools = ready;
            }
        }
        return new FfmpegStatus()
                .setEnabled(true)
                .setRunning(current.isRunning())
                .setReady(true)
                .setVersion(version)
                .setPath(ready.ffmpeg().toString())
                .setPlatform(platformId())
                .setDownloadUrl(current.getDownloadUrl())
                .setMessage("已就绪");
    }

    /**
     * 异步下载并安装；正在下载或已就绪时直接返回当前状态
     */
    public synchronized FfmpegStatus ensureAsync() throws BusinessException {
        return ensureAsync(null);
    }

    /**
     * 异步下载并安装，可指定下载地址。
     *
     * @param customUrl 自定义 zip 地址；为空则用配置里的 download-base / mirror。
     *                  只接受 http(s)，避免被写成 file:// 或本地路径
     */
    public synchronized FfmpegStatus ensureAsync(String customUrl) throws BusinessException {
        if (!ffmpegProp.isEnabled()) {
            throw new BusinessException("字幕抽取功能未启用");
        }
        String normalized = normalizeUrl(customUrl);
        if (peek().isPresent()) {
            return status();
        }
        String platform = platformId();
        if (platform == null) {
            throw new BusinessException("当前平台不支持自动下载 ffmpeg，请手动配置 elysiananime.ffmpeg.path");
        }
        if (!running.compareAndSet(false, true)) {
            return status();
        }
        // 每次触发都覆盖：这次不传 url 就该回到配置里的默认地址
        this.overrideUrl = normalized;
        String asset = assetName(platform);
        status = new FfmpegStatus()
                .setEnabled(true)
                .setRunning(true)
                .setReady(false)
                .setPlatform(platform)
                .setDownloadUrl(firstCandidate(asset))
                .setMessage("开始下载");
        try {
            worker.execute(this::install);
        } catch (RuntimeException e) {
            running.set(false);
            status.setRunning(false).setMessage("启动下载任务失败：" + e.getMessage());
            throw new BusinessException("启动下载任务失败");
        }
        return status;
    }

    /**
     * 真正的下载安装流程，异常全部转成状态，不往外抛
     */
    private void install() {
        Path home = Paths.get(StrUtil.blankToDefault(ffmpegProp.getHome(), "./Files/tools/ffmpeg/"));
        Path archive = null;
        try {
            String platform = platformId();
            String asset = assetName(platform);
            Files.createDirectories(home);
            archive = home.resolve(asset + ".part");
            download(asset, archive);

            Path binDir = home.resolve("bin");
            Files.createDirectories(binDir);
            boolean windows = isWindows();
            extractBinaries(archive, binDir, windows);
            markExecutable(binDir.resolve(executableName("ffmpeg", windows)));
            Path ffprobe = binDir.resolve(executableName("ffprobe", windows));
            if (Files.isRegularFile(ffprobe)) {
                markExecutable(ffprobe);
            }

            FfmpegTools tools = peek().orElse(null);
            if (tools == null) {
                throw new IOException("解压后未找到 ffmpeg 可执行文件");
            }
            String version = probeVersion(tools.ffmpeg());
            if (version == null) {
                throw new IOException("下载的 ffmpeg 无法执行，可能是文件损坏或架构不匹配");
            }
            cachedTools = new FfmpegTools(tools.ffmpeg(), tools.ffprobe(), version);
            status.setReady(true).setVersion(version).setPath(tools.ffmpeg().toString()).setMessage("已就绪");
            log.info("ffmpeg 安装完成 version={} path={}", version, tools.ffmpeg());
        } catch (Exception e) {
            log.error("ffmpeg 安装失败", e);
            status.setReady(false).setMessage("下载失败：" + e.getMessage());
        } finally {
            if (archive != null) {
                try {
                    Files.deleteIfExists(archive);
                } catch (IOException ignored) {
                    // 临时文件删不掉不影响主流程
                }
            }
            status.setRunning(false);
            running.set(false);
        }
    }

    /**
     * 依次尝试直连与镜像地址，任一成功即返回
     */
    private void download(String asset, Path target) throws IOException {
        List<String> urls = candidateUrls(asset);
        IOException last = null;
        for (String url : urls) {
            try {
                log.info("开始下载 ffmpeg: {}", url);
                status.setMessage("下载中").setDownloadUrl(url).setDownloadedBytes(0).setTotalBytes(0);
                fetch(url, target);
                if (Files.size(target) < MIN_ARCHIVE_BYTES) {
                    throw new IOException("下载内容仅 " + Files.size(target) + " 字节，疑似不是压缩包");
                }
                return;
            } catch (IOException e) {
                last = e;
                log.warn("下载失败 {}: {}", url, e.getMessage());
                try {
                    Files.deleteIfExists(target);
                } catch (IOException ignored) {
                    // 下一轮会覆盖
                }
            }
        }
        throw last == null ? new IOException("没有可用的下载地址") : last;
    }

    private List<String> candidateUrls(String asset) {
        return candidateUrls(asset, ffmpegProp.getDownloadBase(), ffmpegProp.getMirror(), overrideUrl);
    }

    /**
     * 候选下载地址：手动地址优先且不做回退；否则按 download-base → mirror 顺序
     */
    static List<String> candidateUrls(String asset, String downloadBase, String mirror, String custom) {
        // 手动指定地址时只认它：用户明确要换源，再回退到拉不动的默认源没有意义
        if (StrUtil.isNotBlank(custom)) {
            return List.of(custom.trim());
        }
        List<String> urls = new ArrayList<>(2);
        String base = StrUtil.removeSuffix(StrUtil.blankToDefault(downloadBase, "").trim(), "/");
        if (StrUtil.isNotBlank(base)) {
            urls.add(base + "/" + asset);
        }
        String mirrorBase = StrUtil.removeSuffix(StrUtil.blankToDefault(mirror, "").trim(), "/");
        if (StrUtil.isNotBlank(mirrorBase) && StrUtil.isNotBlank(base) && !mirrorBase.equals(base)) {
            urls.add(mirrorBase + "/" + base + "/" + asset);
        }
        return urls;
    }

    /**
     * 第一个候选地址，仅用于把「正在下载哪个地址」显示到前端
     */
    private String firstCandidate(String asset) {
        List<String> urls = candidateUrls(asset);
        return urls.isEmpty() ? null : urls.get(0);
    }

    /**
     * 校验自定义下载地址：只允许 http/https，且必须有主机名
     */
    static String normalizeUrl(String raw) throws BusinessException {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        String url = raw.trim();
        if (url.length() > 2048) {
            throw new BusinessException("下载地址过长");
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                throw new BusinessException("下载地址必须以 http:// 或 https:// 开头");
            }
            if (StrUtil.isBlank(uri.getHost())) {
                throw new BusinessException("下载地址缺少主机名");
            }
            return url;
        } catch (URISyntaxException e) {
            throw new BusinessException("下载地址格式不正确");
        }
    }

    /**
     * 流式下载，顺带把进度写进状态对象
     */
    private void fetch(String url, Path target) throws IOException {
        HttpRequest request = HttpRequest.get(url)
                .timeout(DOWNLOAD_TIMEOUT_MS)
                // GitHub 的 release 资源是 302 到 objects.githubusercontent.com，必须显式跟跳
                .setFollowRedirects(true)
                .setMaxRedirectCount(5);
        if ("true".equalsIgnoreCase(StrUtil.blankToDefault(proxyProp.getEnable(), "false"))) {
            request.setProxy(proxyProp.getProxy());
        }
        // execute() 会把整个响应读进内存（这个包接近 200MB），必须用 executeAsync 走流式
        try (HttpResponse response = request.executeAsync()) {
            if (!response.isOk()) {
                throw new IOException("HTTP " + response.getStatus());
            }
            long total = response.contentLength();
            status.setTotalBytes(Math.max(total, 0));
            long done = 0;
            try (InputStream in = response.bodyStream();
                 OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                    done += read;
                    status.setDownloadedBytes(done);
                }
            }
        }
    }

    /**
     * 从 BtbN 的 zip 里取出 {@code bin/} 下的 ffmpeg 与 ffprobe，其余文件一律不解压
     */
    static void extractBinaries(Path archive, Path targetDir, boolean windows) throws IOException {
        String ffmpegName = executableName("ffmpeg", windows);
        String ffprobeName = executableName("ffprobe", windows);
        boolean gotFfmpeg = false;
        boolean gotFfprobe = false;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                String base = name.substring(name.lastIndexOf('/') + 1);
                boolean isFfmpeg = base.equals(ffmpegName);
                boolean isFfprobe = base.equals(ffprobeName);
                if (!isFfmpeg && !isFfprobe) {
                    continue;
                }
                // 只认 bin 目录，避免把 doc/examples 里的同名文件解出来
                if (!name.contains("/bin/")) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, targetDir.resolve(base), StandardCopyOption.REPLACE_EXISTING);
                }
                gotFfmpeg |= isFfmpeg;
                gotFfprobe |= isFfprobe;
            }
        }
        if (!gotFfmpeg) {
            throw new IOException("压缩包内没有 bin/" + ffmpegName);
        }
        if (!gotFfprobe) {
            throw new IOException("压缩包内没有 bin/" + ffprobeName);
        }
    }

    private static void markExecutable(Path file) throws IOException {
        if (isWindows() || !Files.exists(file)) {
            return;
        }
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException ignored) {
            // Windows / 非 posix 文件系统直接跳过
        }
    }

    /**
     * 在系统 PATH 里找可执行文件；找不到返回 null
     */
    static Path findOnPath(String executable) {
        return findOnPath(executable, System.getenv("PATH"));
    }

    /**
     * 在给定的 PATH 字符串里找可执行文件，抽出来便于单测
     */
    static Path findOnPath(String executable, String pathEnv) {
        if (StrUtil.isBlank(pathEnv)) {
            return null;
        }
        for (String dir : pathEnv.split(File.pathSeparator)) {
            if (StrUtil.isBlank(dir)) {
                continue;
            }
            try {
                Path candidate = Paths.get(dir.trim(), executable);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return candidate;
                }
            } catch (InvalidPathException ignored) {
                // PATH 里混了非法路径，跳过继续找
            }
        }
        return null;
    }

    /**
     * 跑一次 {@code -version} 取版本号；失败返回 null
     */
    static String probeVersion(Path executable) {
        Process process = null;
        try {
            process = new ProcessBuilder(executable.toString(), "-version")
                    .redirectErrorStream(true)
                    .start();
            String output;
            try (InputStream in = process.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!process.waitFor(VERSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            int index = output.indexOf("version ");
            if (index < 0) {
                return null;
            }
            String rest = output.substring(index + "version ".length()).trim();
            int end = 0;
            while (end < rest.length() && !Character.isWhitespace(rest.charAt(end))) {
                end++;
            }
            return end == 0 ? null : rest.substring(0, end);
        } catch (Exception e) {
            return null;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * 平台标识；不支持的平台返回 null
     */
    static String platformId() {
        return platformId(System.getProperty("os.name"), System.getProperty("os.arch"));
    }

    static String platformId(String osName, String osArch) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        boolean arm = arch.contains("aarch64") || arch.contains("arm64");
        if (os.contains("win")) {
            return arm ? "windows-arm64" : "windows-x64";
        }
        if (os.contains("linux")) {
            return arm ? "linux-arm64" : "linux-x64";
        }
        return null;
    }

    /**
     * BtbN 静态构建的资产名
     */
    static String assetName(String platform) {
        return switch (platform) {
            case "windows-x64" -> "ffmpeg-master-latest-win64-gpl.zip";
            case "windows-arm64" -> "ffmpeg-master-latest-winarm64-gpl.zip";
            case "linux-x64" -> "ffmpeg-master-latest-linux64-gpl.zip";
            case "linux-arm64" -> "ffmpeg-master-latest-linuxarm64-gpl.zip";
            default -> throw new IllegalArgumentException("暂不支持的平台：" + platform);
        };
    }

    private static String executableName(String base, boolean windows) {
        return windows ? base + ".exe" : base;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
