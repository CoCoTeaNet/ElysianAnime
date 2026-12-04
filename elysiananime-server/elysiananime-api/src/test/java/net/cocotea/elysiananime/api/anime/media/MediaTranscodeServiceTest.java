package net.cocotea.elysiananime.api.anime.media;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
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
}
