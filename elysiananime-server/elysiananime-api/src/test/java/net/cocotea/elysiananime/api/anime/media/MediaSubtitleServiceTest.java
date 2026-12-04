package net.cocotea.elysiananime.api.anime.media;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内封字幕：轨解析、语言文案与 ffmpeg 参数
 */
class MediaSubtitleServiceTest {

    private static final Path FFMPEG = Path.of("/opt/ffmpeg/bin/ffmpeg");
    private static final Path SOURCE = Path.of("/media/1003/12.mkv");

    @Test
    void parseProbe_keepsTextTracksAndUsesAbsoluteIndex() {
        String json = """
                {
                  "streams": [
                    {"index":0,"codec_type":"video","codec_name":"h264"},
                    {"index":1,"codec_type":"audio","codec_name":"aac","tags":{"language":"jpn"}},
                    {"index":2,"codec_type":"subtitle","codec_name":"subrip","tags":{"language":"chi","title":"简体中文"}},
                    {"index":3,"codec_type":"subtitle","codec_name":"ass","tags":{"language":"eng"}},
                    {"index":4,"codec_type":"subtitle","codec_name":"hdmv_pgs_subtitle","tags":{"language":"chi"}}
                  ]
                }
                """;
        List<SubtitleTrack> tracks = MediaSubtitleService.parseProbe(json);

        // PGS 是图形字幕，转不了文本，不该出现在选项里
        assertEquals(2, tracks.size());
        assertEquals(2, tracks.get(0).getIndex());
        assertEquals("subrip", tracks.get(0).getCodec());
        assertEquals("简体中文", tracks.get(0).getLabel());
        assertEquals(3, tracks.get(1).getIndex());
        assertEquals("英语", tracks.get(1).getLabel());
    }

    @Test
    void parseProbe_fallsBackToPositionWhenNoLanguageOrTitle() {
        String json = """
                {
                  "streams": [
                    {"index":2,"codec_type":"subtitle","codec_name":"mov_text"},
                    {"index":3,"codec_type":"subtitle","codec_name":"subrip"}
                  ]
                }
                """;
        List<SubtitleTrack> tracks = MediaSubtitleService.parseProbe(json);

        assertEquals("字幕 1", tracks.get(0).getLabel());
        assertEquals("字幕 2", tracks.get(1).getLabel());
        assertFalse(tracks.get(0).isDefault());
    }

    @Test
    void parseProbe_readsDefaultFlagAndUnknownLanguage() {
        String json = """
                {
                  "streams": [
                    {"index":5,"codec_type":"subtitle","codec_name":"ass",
                     "tags":{"language":"kor"},"disposition":{"default":1}}
                  ]
                }
                """;
        List<SubtitleTrack> tracks = MediaSubtitleService.parseProbe(json);

        assertEquals(1, tracks.size());
        assertTrue(tracks.get(0).isDefault());
        assertEquals("韩语", tracks.get(0).getLabel());
    }

    @Test
    void parseProbe_brokenJsonReturnsEmpty() {
        assertTrue(MediaSubtitleService.parseProbe("not json").isEmpty());
        assertTrue(MediaSubtitleService.parseProbe("").isEmpty());
        assertTrue(MediaSubtitleService.parseProbe("{\"streams\":[]}").isEmpty());
    }

    @Test
    void languageLabel_normalizesIsoCodes() {
        assertEquals("简体中文", MediaSubtitleService.languageLabel("zh-CN"));
        assertEquals("简体中文", MediaSubtitleService.languageLabel(" ZHO "));
        assertEquals("繁体中文", MediaSubtitleService.languageLabel("zh-Hant"));
        assertEquals("日语", MediaSubtitleService.languageLabel("jpn"));
        // 认不出来的语言码原样返回，比「字幕 1」有信息量
        assertEquals("tlh", MediaSubtitleService.languageLabel("tlh"));
        assertEquals(null, MediaSubtitleService.languageLabel("und"));
        assertEquals(null, MediaSubtitleService.languageLabel(""));
    }

    @Test
    void buildCommand_mapsAbsoluteStreamIndexToWebVtt() {
        Path output = Path.of("/tmp/7-1-2-s3.vtt.1.part");
        List<String> cmd = MediaSubtitleService.buildCommand(FFMPEG, SOURCE, 3, output);

        assertEquals(FFMPEG.toString(), cmd.get(0));
        assertEquals("0:3", cmd.get(cmd.indexOf("-map") + 1));
        assertEquals("webvtt", cmd.get(cmd.indexOf("-c:s") + 1));
        assertEquals("webvtt", cmd.get(cmd.indexOf("-f") + 1));
        assertEquals(output.toString(), cmd.get(cmd.size() - 1));
    }
}
