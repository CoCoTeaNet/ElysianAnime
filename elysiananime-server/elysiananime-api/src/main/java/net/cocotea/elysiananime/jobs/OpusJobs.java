package net.cocotea.elysiananime.jobs;

import cn.hutool.core.date.DateUtil;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.fastjson2.JSON;
import net.cocotea.elysiananime.api.anime.model.dto.RssWorksStatusDTO;
import net.cocotea.elysiananime.api.anime.rss.MiKanRss;
import net.cocotea.elysiananime.api.anime.service.AniSpiderService;
import net.cocotea.elysiananime.common.constant.RedisKeyConst;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.common.service.RedisService;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;
import org.noear.solon.scheduling.annotation.Scheduled;

/**
 * rss订阅调度服务
 *
 * @author CoCoTea
 * @version  v2.0.0
 */
@Component
@Slf4j
public class OpusJobs {

    @Inject
    private RedisService redisService;

    @Inject
    private MiKanRss miKanRss;

    @Inject
    private AniSpiderService aniSpiderService;

    @Scheduled(cron = "0 0/5 * * * ?")
    public void scanBt() {
        // 每一步各自容错：qB 异常时只记日志，不影响其它步骤继续执行
        // 定时重命名
        try {
            miKanRss.doRenameBtV2();
        } catch (Exception e) {
            log.error("scanBt >>>>> 重命名任务执行失败：{}", e.getMessage(), e);
        }
        // 清理历史记录
        try {
            miKanRss.clearHistory();
        } catch (Exception e) {
            log.error("scanBt >>>>> 清理历史任务执行失败：{}", e.getMessage(), e);
        }
        try {
            miKanRss.doCloseSubscribe();
        } catch (Exception e) {
            log.error("scanBt >>>>> 关闭订阅任务执行失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 定时自动获取番剧信息
     */
    @Scheduled(cron = "0 0 2 ? * MON")
    public void autoFetchOpus() {
        try {
            aniSpiderService.autoFetchOpus();
        } catch (BusinessException ex) {
            log.error("autoFetchOpus >>> error,msg={}", ex.getMessage());
        }
    }

    @Scheduled(cron = "0 0 0/6 * * ?")
    public void scanRss() {
        RssWorksStatusDTO worksStatusDTO = new RssWorksStatusDTO().setLastExecTime(DateUtil.now());
        // 获取订阅番剧并下载
        try {
            worksStatusDTO.setExecMessage("执行ing...");
            miKanRss.doFindRssOpusAndDownload();
            worksStatusDTO.setExecMessage("执行完成！！！");
        } catch (Exception ex) {
            worksStatusDTO.setExecMessage("运行异常：" + ex.getMessage());
            log.error("scanRss >>> error,msg={}", ex.getMessage());
        }
        redisService.save(RedisKeyConst.RSS_WORKS_STATUS, JSON.toJSONString(worksStatusDTO));
    }

}
