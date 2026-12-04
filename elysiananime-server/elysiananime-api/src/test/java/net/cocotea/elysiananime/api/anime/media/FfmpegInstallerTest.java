package net.cocotea.elysiananime.api.anime.media;

import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.properties.FfmpegProp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ffmpeg 供给层：平台映射、zip 解压筛选、路径探测
 */
class FfmpegInstallerTest {

    @Test
    void platformId_mapsSupportedPlatforms() {
        assertEquals("windows-x64", FfmpegInstaller.platformId("Windows 11", "amd64"));
        assertEquals("windows-arm64", FfmpegInstaller.platformId("Windows 11", "aarch64"));
        assertEquals("linux-x64", FfmpegInstaller.platformId("Linux", "amd64"));
        assertEquals("linux-arm64", FfmpegInstaller.platformId("Linux", "aarch64"));
        assertEquals("linux-arm64", FfmpegInstaller.platformId("Linux", "arm64"));
        assertNull(FfmpegInstaller.platformId("Mac OS X", "x86_64"));
    }

    @Test
    void assetName_matchesBtbNAssets() {
        assertEquals("ffmpeg-master-latest-win64-gpl.zip", FfmpegInstaller.assetName("windows-x64"));
        assertEquals("ffmpeg-master-latest-linux64-gpl.zip", FfmpegInstaller.assetName("linux-x64"));
        assertEquals("ffmpeg-master-latest-linuxarm64-gpl.zip", FfmpegInstaller.assetName("linux-arm64"));
        assertThrows(IllegalArgumentException.class, () -> FfmpegInstaller.assetName("mac-x64"));
    }

    @Test
    void extractBinaries_picksOnlyBinEntries(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("ffmpeg.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            put(out, "ffmpeg-master-latest-linux64-gpl/bin/ffmpeg", "ffmpeg-binary");
            put(out, "ffmpeg-master-latest-linux64-gpl/bin/ffprobe", "ffprobe-binary");
            put(out, "ffmpeg-master-latest-linux64-gpl/bin/ffplay", "should-be-skipped");
            put(out, "ffmpeg-master-latest-linux64-gpl/doc/ffmpeg", "doc-should-be-skipped");
            put(out, "README.txt", "readme");
        }
        Path target = Files.createDirectories(dir.resolve("bin"));
        FfmpegInstaller.extractBinaries(zip, target, false);

        assertTrue(Files.isRegularFile(target.resolve("ffmpeg")));
        assertTrue(Files.isRegularFile(target.resolve("ffprobe")));
        assertEquals("ffmpeg-binary", Files.readString(target.resolve("ffmpeg")));
        assertFalse(Files.exists(target.resolve("ffplay")));
        // doc 目录下的同名文件不能覆盖 bin 里的
        assertEquals("ffmpeg-binary", Files.readString(target.resolve("ffmpeg")));
    }

    @Test
    void extractBinaries_rejectsArchiveWithoutFfprobe(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("broken.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            put(out, "ffmpeg-master/bin/ffmpeg", "only-ffmpeg");
        }
        Path target = Files.createDirectories(dir.resolve("bin"));
        IOException error = assertThrows(IOException.class,
                () -> FfmpegInstaller.extractBinaries(zip, target, false));
        assertTrue(error.getMessage().contains("ffprobe"));
    }

    @Test
    void peek_prefersManualPath(@TempDir Path dir) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path manualDir = Files.createDirectories(dir.resolve("manual"));
        Files.writeString(manualDir.resolve(windows ? "ffmpeg.exe" : "ffmpeg"), "x");
        Files.writeString(manualDir.resolve(windows ? "ffprobe.exe" : "ffprobe"), "x");

        FfmpegInstaller installer = installer(newProp(manualDir.toString(), dir.resolve("home")));

        Optional<FfmpegTools> tools = installer.peek();
        assertTrue(tools.isPresent());
        assertEquals(manualDir.resolve(windows ? "ffmpeg.exe" : "ffmpeg"), tools.get().ffmpeg());
        assertEquals(manualDir.resolve(windows ? "ffprobe.exe" : "ffprobe"), tools.get().ffprobe());
    }

    @Test
    void peek_usesHomeBinWhenNoManualPath(@TempDir Path dir) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path home = dir.resolve("home");
        Path bin = Files.createDirectories(home.resolve("bin"));
        Files.writeString(bin.resolve(windows ? "ffmpeg.exe" : "ffmpeg"), "x");

        FfmpegInstaller installer = installer(newProp("", home));

        Optional<FfmpegTools> tools = installer.peek();
        assertTrue(tools.isPresent());
        // 没有 ffprobe 时仍可用，只是 probe 为 null
        assertNull(tools.get().ffprobe());
    }

    @Test
    void require_failsWithActionableMessageWhenMissing(@TempDir Path dir) throws Exception {
        // 本机 PATH 里已有 ffmpeg 时 peek() 会直接命中，缺失分支无从触发
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        assumeTrue(FfmpegInstaller.findOnPath(windows ? "ffmpeg.exe" : "ffmpeg") == null);
        FfmpegInstaller installer = installer(newProp("", dir.resolve("empty")));
        BusinessException error = assertThrows(BusinessException.class, installer::require);
        assertTrue(error.getErrorMsg().contains("下载"));
    }

    @Test
    void require_failsWhenDisabled(@TempDir Path dir) throws Exception {
        FfmpegProp prop = newProp("", dir);
        prop.setEnabled(false);
        FfmpegInstaller installer = installer(prop);
        BusinessException error = assertThrows(BusinessException.class, installer::require);
        assertTrue(error.getErrorMsg().contains("未启用"));
        assertTrue(installer.peek().isEmpty());
    }

    @Test
    void peek_fallsBackToSystemPath(@TempDir Path dir) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        assumeTrue(FfmpegInstaller.findOnPath(windows ? "ffmpeg.exe" : "ffmpeg") != null,
                "本机 PATH 里没有 ffmpeg，跳过 PATH 兜底断言");

        FfmpegInstaller installer = installer(newProp("", dir.resolve("empty")));

        Optional<FfmpegTools> tools = installer.peek();
        assertTrue(tools.isPresent());
        // 不是配置目录下的那份，而是 PATH 里找到的系统 ffmpeg
        assertFalse(tools.get().ffmpeg().startsWith(dir));
    }

    @Test
    void findOnPath_picksFirstExecutableMatch(@TempDir Path dir) throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String name = windows ? "ffmpeg.exe" : "ffmpeg";
        Path bin = Files.createDirectories(dir.resolve("bin"));
        Path empty = Files.createDirectories(dir.resolve("empty"));
        Path executable = Files.writeString(bin.resolve(name), "x");
        markExecutable(executable);

        // 前面的空目录要能跳过，继续找到后面的有效目录
        String pathEnv = empty + File.pathSeparator + bin;
        assertEquals(executable, FfmpegInstaller.findOnPath(name, pathEnv));
        assertNull(FfmpegInstaller.findOnPath(name, empty.toString()));
        assertNull(FfmpegInstaller.findOnPath(name, null));
        assertNull(FfmpegInstaller.findOnPath(name, ""));
    }

    @Test
    void normalizeUrl_acceptsHttpAndHttps() throws Exception {
        assertEquals("https://example.com/ffmpeg.zip", FfmpegInstaller.normalizeUrl("  https://example.com/ffmpeg.zip "));
        assertEquals("http://example.com/ffmpeg.zip", FfmpegInstaller.normalizeUrl("http://example.com/ffmpeg.zip"));
        assertNull(FfmpegInstaller.normalizeUrl(""));
        assertNull(FfmpegInstaller.normalizeUrl(null));
    }

    @Test
    void normalizeUrl_rejectsNonHttpSchemes() {
        assertThrows(BusinessException.class, () -> FfmpegInstaller.normalizeUrl("file:///etc/passwd"));
        assertThrows(BusinessException.class, () -> FfmpegInstaller.normalizeUrl("ftp://example.com/a.zip"));
        assertThrows(BusinessException.class, () -> FfmpegInstaller.normalizeUrl("/tmp/a.zip"));
        assertThrows(BusinessException.class, () -> FfmpegInstaller.normalizeUrl("https:///a.zip"));
    }

    @Test
    void candidateUrls_prefersCustomAddressAndSkipsFallback() {
        List<String> urls = FfmpegInstaller.candidateUrls(
                "ffmpeg.zip", "https://example.com/latest", "https://mirror.example.com", "https://cdn.example.com/ffmpeg.zip");
        assertEquals(List.of("https://cdn.example.com/ffmpeg.zip"), urls);
    }

    @Test
    void candidateUrls_usesBaseThenMirror() {
        List<String> urls = FfmpegInstaller.candidateUrls(
                "ffmpeg.zip", "https://example.com/latest/", "https://mirror.example.com", "");
        // mirror 会拼在 base 前面，形成 ghfast 这类加速前缀
        assertEquals(List.of(
                "https://example.com/latest/ffmpeg.zip",
                "https://mirror.example.com/https://example.com/latest/ffmpeg.zip"), urls);
    }

    private static FfmpegProp newProp(String manualPath, Path home) {
        FfmpegProp prop = new FfmpegProp();
        prop.setEnabled(true);
        prop.setPath(manualPath);
        prop.setHome(home.toString());
        prop.setDownloadBase("https://example.com/latest");
        prop.setMirror("");
        return prop;
    }

    private static FfmpegInstaller installer(FfmpegProp prop) throws Exception {
        FfmpegInstaller installer = new FfmpegInstaller();
        Field field = FfmpegInstaller.class.getDeclaredField("ffmpegProp");
        field.setAccessible(true);
        field.set(installer, prop);
        return installer;
    }

    private static void markExecutable(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException ignored) {
            // Windows 按扩展名判断可执行，不用设权限
        }
    }

    private static void put(ZipOutputStream out, String name, String content) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(content.getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }
}
