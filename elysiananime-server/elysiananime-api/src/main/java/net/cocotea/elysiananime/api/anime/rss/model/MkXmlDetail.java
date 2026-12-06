package net.cocotea.elysiananime.api.anime.rss.model;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;

@Data
@Accessors(chain = true)
public class MkXmlDetail {

    /**
     * RSS 频道标题（通常是番剧名，不含字幕组）
     * <p>
     * 解析不到 Bangumi 条目时用它来兜底创建番剧，避免冷门番完全无法订阅
     */
    private String channelTitle;

    /**
     * 资源信息集合
     */
    List<MkXmlItem> itemList;

    /**
     * 标题碎片（按空格拆分）
     */
    private List<List<String>> titleFragmentList;

    /**
     * 集数索引（从0开始）
     */
    private List<List<String>> episodeIndexList;

}
