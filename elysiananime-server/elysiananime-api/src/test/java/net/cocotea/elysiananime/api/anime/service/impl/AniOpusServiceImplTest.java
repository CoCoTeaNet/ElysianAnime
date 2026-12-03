package net.cocotea.elysiananime.api.anime.service.impl;

import net.cocotea.elysiananime.api.anime.model.vo.AniOpusHomeVO;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.List;

/**
 * 首页「已看完」判定（不连库）。
 * <p>
 * 口径：只认观看状态 {@code read_status = 1}，不用播放进度反推。
 * 见 doc/plan/playback-media-rework.md §6 的 {@code isCompleted} 字段定义。
 *
 * @author CoCoTea
 * @since 3.3.2
 */
public class AniOpusServiceImplTest {

    private final AniOpusServiceImpl service = new AniOpusServiceImpl();

    @Test
    public void readingStatusIsNotFinishedEvenIfAllEpisodesWatched() throws Exception {
        // 回归：连载番追平当时的最后一集，read_status 仍是 2（在看），不能打 ✓
        AniOpusHomeVO row = baseRow(2, 12, "12");
        fillUpdateState(row);
        Assertions.assertEquals(0, row.getIsCompleted());
        Assertions.assertEquals(12, row.getTotalEpisodes());
    }

    @Test
    public void manualFinishedShowsCheckEvenIfProgressIncomplete() throws Exception {
        // 手动标记「已看完」时进度行并不完整（只看了 5 集），仍要算看完
        AniOpusHomeVO row = baseRow(1, 5, "12");
        fillUpdateState(row);
        Assertions.assertEquals(1, row.getIsCompleted());
    }

    @Test
    public void notReadIsNotFinishedEvenIfAllEpisodesWatched() throws Exception {
        // 手动标记「未看」必须生效，即使每集都有完成记录
        AniOpusHomeVO row = baseRow(0, 12, "12");
        fillUpdateState(row);
        Assertions.assertEquals(0, row.getIsCompleted());
    }

    @Test
    public void nullReadStatusIsNotFinished() throws Exception {
        AniOpusHomeVO row = new AniOpusHomeVO().setEpisodes("12").setMediaCount(12).setMainMediaCount(12);
        fillUpdateState(row);
        Assertions.assertEquals(0, row.getIsCompleted());
    }

    @Test
    public void hasUpdateStillFollowsCaughtUp() throws Exception {
        // NEW 仍按「是否追上最新正片集」判定，不受本次改动影响
        AniOpusHomeVO behind = baseRow(2, 5, "12");
        behind.setLastEpisodeKey("5").setMediaLatestKey("12");
        fillUpdateState(behind);
        Assertions.assertEquals(1, behind.getHasUpdate());

        AniOpusHomeVO caughtUp = baseRow(1, 12, "12");
        caughtUp.setLastEpisodeKey("12").setMediaLatestKey("12");
        fillUpdateState(caughtUp);
        Assertions.assertEquals(0, caughtUp.getHasUpdate());
    }

    @Test
    public void normalizeChineseStatusToCode() throws Exception {
        // 旧链接带的是中文，落到 tinyint 列会被 MySQL 隐式转成 0，必须在服务端先转码值
        Assertions.assertEquals(List.of("1"), normalizeReadStatus(List.of("已看")));
        Assertions.assertEquals(List.of("2"), normalizeReadStatus(List.of("正在观看")));
        Assertions.assertEquals(List.of("0"), normalizeReadStatus(List.of("未看")));
        Assertions.assertEquals(List.of("1", "0"), normalizeReadStatus(List.of("已看", "未看")));
    }

    @Test
    public void normalizeStatusCodePassThrough() throws Exception {
        Assertions.assertEquals(List.of("1"), normalizeReadStatus(List.of("1")));
        Assertions.assertEquals(List.of("1", "2"), normalizeReadStatus(List.of("1", "2")));
        Assertions.assertEquals(List.of("2"), normalizeReadStatus(List.of(" 2 ")));
    }

    @Test
    public void normalizeUnknownStatusDropped() throws Exception {
        Assertions.assertNull(normalizeReadStatus(null));
        Assertions.assertNull(normalizeReadStatus(List.of()));
        Assertions.assertNull(normalizeReadStatus(List.of("不存在的状态")));
        Assertions.assertNull(normalizeReadStatus(List.of("")));
    }

    private AniOpusHomeVO baseRow(Integer readStatus, Integer completedCount, String episodes) {
        return new AniOpusHomeVO()
                .setId(BigInteger.ONE)
                .setEpisodes(episodes)
                .setReadStatus(readStatus)
                .setCompletedCount(completedCount)
                .setMediaCount(12)
                .setMainMediaCount(12)
                .setIsFollow(1);
    }

    private void fillUpdateState(AniOpusHomeVO row) throws Exception {
        Method method = AniOpusServiceImpl.class.getDeclaredMethod("fillUpdateState", AniOpusHomeVO.class);
        method.setAccessible(true);
        method.invoke(service, row);
    }

    @SuppressWarnings("unchecked")
    private List<String> normalizeReadStatus(List<String> status) throws Exception {
        Method method = AniOpusServiceImpl.class.getDeclaredMethod("normalizeReadStatus", List.class);
        method.setAccessible(true);
        return (List<String>) method.invoke(service, status);
    }
}
