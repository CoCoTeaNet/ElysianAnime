package net.cocotea.elysiananime.api.anime.media;

import net.cocotea.elysiananime.properties.FfmpegProp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 兼容链路：编码判定与 ffmpeg 参数
 */
class MediaTranscodeServiceTest {

    private static final Path FFMPEG = Path.of("/opt/ffmpeg/bin/ffmpeg");

    @Test
    void parseProbe_h264AacCanCopyBoth() {
        String json = """
                {
                  "streams": [
                    {"codec_type":"video","codec_name":"h264","pix_fmt":"yuv420p","width":1920,"height":1080},
                    {"codec_type":"audio","codec_name":"aac","channels":2}
                  ],
                  "format": {"duration": "1440.512"}
                }
                """;
        MediaTranscodeService.Probe probe = MediaTranscodeService.parseProbe(json);

        assertEquals("h264", probe.videoCodec());
        assertEquals("aac", probe.audioCodec());
        assertEquals(1440.512, probe.durationSec(), 0.001);
        assertTrue(probe.copyVideo());
        assertTrue(probe.copyAudio());
    }

    @Test
    void parseProbe_hevc10bitDtsMustTranscode() {
        String json = """
                {
                  "streams": [
                    {"codec_type":"video","codec_name":"hevc","pix_fmt":"yuv420p10le"},
                    {"codec_type":"audio","codec_name":"dts"}
                  ],
                  "format": {"duration": "1420"}
                }
                """;
        MediaTranscodeService.Probe probe = MediaTranscodeService.parseProbe(json);

        assertFalse(probe.copyVideo());
        assertFalse(probe.copyAudio());
    }

    @Test
    void parseProbe_skipsAttachedCoverArt() {
        String json = """
                {
                  "streams": [
                    {"codec_type":"video","codec_name":"mjpeg","pix_fmt":"yuvj420p"},
                    {"codec_type":"video","codec_name":"h264","pix_fmt":"yuvj420p"},
                    {"codec_type":"audio","codec_name":"mp3"}
                  ],
                  "format": {"duration": "24"}
                }
                """;
        MediaTranscodeService.Probe probe = MediaTranscodeService.parseProbe(json);

        assertEquals("h264", probe.videoCodec());
        assertTrue(probe.copyVideo());
        assertTrue(probe.copyAudio());
    }

    @Test
    void parseProbe_brokenJsonFallsBackToTranscode() {
        MediaTranscodeService.Probe probe = MediaTranscodeService.parseProbe("not-json");

        assertFalse(probe.copyVideo());
        assertFalse(probe.copyAudio());
        assertEquals(0, probe.durationSec(), 0.001);
    }

    @Test
    void buildCommand_copyModeDoesNotReencode() {
        MediaTranscodeService.Probe probe = new MediaTranscodeService.Probe("h264", "yuv420p", "aac", 1440);
        List<String> cmd = MediaTranscodeService.buildCommand(FFMPEG, "/media/1.mkv", Path.of("/tmp/1.mp4"), probe);

        assertTrue(cmd.contains("copy"));
        assertFalse(cmd.contains("libx264"));
        assertFalse(cmd.contains("aac"));
        // 字幕与附件不能进 MP4
        assertTrue(cmd.contains("-sn"));
        assertTrue(cmd.contains("-dn"));
        // 每个流都要显式映射，否则 ffmpeg 会把字幕也带进来
        assertEquals(List.of("-map", "0:v:0", "-map", "0:a:0?"), cmd.subList(cmd.indexOf("-map"), cmd.indexOf("-map") + 4));
        assertEquals("pipe:1", cmd.get(cmd.indexOf("-progress") + 1));
        assertTrue(cmd.get(cmd.size() - 1).endsWith("1.mp4"));
    }

    @Test
    void buildCommand_transcodeModeUsesH264AndAac() {
        MediaTranscodeService.Probe probe = new MediaTranscodeService.Probe("hevc", "yuv420p10le", "dts", 1440);
        List<String> cmd = MediaTranscodeService.buildCommand(FFMPEG, "/media/1.mkv", Path.of("/tmp/1.mp4"), probe);

        int videoCodec = cmd.indexOf("-c:v");
        assertEquals("libx264", cmd.get(videoCodec + 1));
        assertTrue(cmd.contains("yuv420p"));
        int audioCodec = cmd.indexOf("-c:a");
        assertEquals("aac", cmd.get(audioCodec + 1));
        assertTrue(cmd.contains("+faststart"));
    }

    /**
     * 异常中断留下的 .part 要清掉，但正在写的（mtime 很新）不能动
     */
    @Test
    void cleanupStaleParts_deletesExpiredKeepsFresh(@TempDir Path home) throws IOException {
        Path stale = Files.write(home.resolve("1-100-200.mp4.part"), new byte[16]);
        Path fresh = Files.write(home.resolve("2-100-300.mp4.part"), new byte[16]);
        long now = System.currentTimeMillis();
        Files.setLastModifiedTime(stale, FileTime.fromMillis(now - 2 * 60 * 60 * 1000L));

        service(home, 1).cleanupStaleParts(home, now, 60 * 60 * 1000L);

        assertFalse(Files.exists(stale), "超过 1 小时的残留应被删除");
        assertTrue(Files.exists(fresh), "新建的 .part 可能是正在写的，必须保留");
    }

    /**
     * .part 也要算进总量，否则峰值会跑到上限之上；但淘汰不能删 .part
     */
    @Test
    void cleanupByCapacity_countsPartButOnlyDeletesOldMp4(@TempDir Path home) throws IOException {
        Path oldMp4 = Files.write(home.resolve("1-10-10.mp4"), new byte[1024]);
        Path freshMp4 = Files.write(home.resolve("2-10-20.mp4"), new byte[1024]);
        Path writing = Files.write(home.resolve("3-10-30.mp4.part"), new byte[1024]);
        Files.setLastModifiedTime(oldMp4, FileTime.fromMillis(System.currentTimeMillis() - 2 * 60 * 60 * 1000L));

        service(home, 1).cleanupByCapacity(null, 2048);

        assertFalse(Files.exists(oldMp4), "最旧的 mp4 应被淘汰");
        assertTrue(Files.exists(freshMp4), "近期生成的文件在保护窗内");
        assertTrue(Files.exists(writing), "正在写的 .part 不能删");
    }

    /**
     * 本次刚产出的文件即使最旧也不能被自己删掉
     */
    @Test
    void cleanupByCapacity_neverDeletesKeep(@TempDir Path home) throws IOException {
        Path keep = Files.write(home.resolve("1-10-10.mp4"), new byte[1024]);
        Path other = Files.write(home.resolve("2-10-20.mp4"), new byte[1024]);
        long old = System.currentTimeMillis() - 2 * 60 * 60 * 1000L;
        Files.setLastModifiedTime(keep, FileTime.fromMillis(old));
        Files.setLastModifiedTime(other, FileTime.fromMillis(old + 1000));

        service(home, 1).cleanupByCapacity(keep, 1024);

        assertTrue(Files.exists(keep), "当次产物必须保留，否则刚返回 READY 就 409");
        assertFalse(Files.exists(other));
    }

    @Test
    void cleanupStaleParts_ignoresMissingDirectory(@TempDir Path home) {
        service(home, 1).cleanupStaleParts(home.resolve("not-there"), System.currentTimeMillis(), 1);
    }

    private static MediaTranscodeService service(Path home, int maxGb) {
        FfmpegProp prop = new FfmpegProp();
        prop.setTranscodeHome(home.toString());
        prop.setTranscodeMaxGb(maxGb);
        MediaTranscodeService service = new MediaTranscodeService();
        try {
            Field field = MediaTranscodeService.class.getDeclaredField("ffmpegProp");
            field.setAccessible(true);
            field.set(service, prop);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return service;
    }
}
