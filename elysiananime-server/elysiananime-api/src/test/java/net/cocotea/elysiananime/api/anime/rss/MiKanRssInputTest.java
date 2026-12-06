package net.cocotea.elysiananime.api.anime.rss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 快速订阅的输入归一化与番名猜测，纯函数，不依赖网络与数据库
 */
class MiKanRssInputTest {

    @Test
    void extractBangumiId_acceptsRssPageAndPlainId() {
        assertEquals("681", MiKanRss.extractBangumiId("https://mikanime.tv/RSS/Bangumi?bangumiId=681&subgroupid=124"));
        assertEquals("681", MiKanRss.extractBangumiId("https://mikanime.tv/Home/Bangumi/681"));
        assertEquals("681", MiKanRss.extractBangumiId("https://mikanani.me/Home/Bangumi/681?ref=search"));
        assertEquals("681", MiKanRss.extractBangumiId("  681  "));
    }

    @Test
    void extractBangumiId_returnsNullWhenMissing() {
        assertNull(MiKanRss.extractBangumiId(""));
        assertNull(MiKanRss.extractBangumiId("https://example.com/feed.xml"));
        assertNull(MiKanRss.extractBangumiId("葬送的芙莉莲"));
    }

    @Test
    void resolveRssUrl_keepsRssLinkAndBuildsFromPageLink() {
        String rss = "https://mikanime.tv/RSS/Bangumi?bangumiId=681&subgroupid=124";
        assertEquals(rss, MiKanRss.resolveRssUrl(rss, "681"));
        assertEquals(
                "https://mikanime.tv/RSS/Bangumi?bangumiId=681",
                MiKanRss.resolveRssUrl("https://mikanime.tv/Home/Bangumi/681", "681")
        );
        // 换了站点就跟着站点走，不要写死 mikanime.tv
        assertEquals(
                "https://mikanani.me/RSS/Bangumi?bangumiId=681",
                MiKanRss.resolveRssUrl("https://mikanani.me/Home/Bangumi/681", "681")
        );
        // 纯 ID 没有站点信息，用默认站点
        assertEquals(
                "https://mikanime.tv/RSS/Bangumi?bangumiId=681",
                MiKanRss.resolveRssUrl("681", "681")
        );
    }

    @Test
    void resolveRssUrl_treatsUnknownInputAsFeedOnlyWhenHttp() {
        assertEquals("https://example.com/feed.xml", MiKanRss.resolveRssUrl("https://example.com/feed.xml", null));
        assertEquals("", MiKanRss.resolveRssUrl("葬送的芙莉莲", null));
    }

    @Test
    void guessOpusName_stripsSubgroupAndEpisodeTail() {
        assertArrayEquals(
                new String[]{"葬送的芙莉莲", "Sousou no Frieren"},
                MiKanRss.guessOpusName("葬送的芙莉莲 / Sousou no Frieren", "")
        );
        // 没有原名时第二项为空
        assertArrayEquals(
                new String[]{"葬送的芙莉莲", ""},
                MiKanRss.guessOpusName("【喵萌奶茶屋】葬送的芙莉莲", "")
        );
    }

    @Test
    void guessOpusName_fallsBackToFirstItemTitle() {
        String[] names = MiKanRss.guessOpusName(
                "",
                "[喵萌奶茶屋&LoliHouse] 葬送的芙莉莲 / Sousou no Frieren - 12 [WebRip 1080p HEVC-10bit AAC][简繁内封字幕]"
        );
        assertEquals("葬送的芙莉莲", names[0]);
        assertEquals("Sousou no Frieren", names[1]);
    }

    @Test
    void guessOpusName_handlesBlankInput() {
        assertArrayEquals(new String[]{"", ""}, MiKanRss.guessOpusName("", ""));
        assertArrayEquals(new String[]{"", ""}, MiKanRss.guessOpusName(null, null));
    }
}
