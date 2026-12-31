package net.cocotea.elysiananime.api.anime.rss;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.lang.Assert;
import cn.hutool.core.lang.Opt;
import cn.hutool.core.lang.RegexPool;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.thread.ThreadUtil;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.ReUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.core.util.XmlUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import net.cocotea.elysiananime.api.anime.media.MediaPathUtils;
import net.cocotea.elysiananime.api.anime.media.MediaScanner;
import net.cocotea.elysiananime.api.anime.model.dto.AniAddOpusTorrentDTO;
import net.cocotea.elysiananime.api.anime.model.dto.AniRssDTO;
import net.cocotea.elysiananime.api.anime.model.po.AniOpus;
import net.cocotea.elysiananime.api.anime.model.vo.AniVideoVO;
import net.cocotea.elysiananime.api.anime.model.vo.QuickSubscribeVO;
import net.cocotea.elysiananime.api.anime.model.vo.RssCountVO;
import net.cocotea.elysiananime.api.anime.rss.model.MkXmlDetail;
import net.cocotea.elysiananime.api.anime.rss.model.RenameInfo;
import net.cocotea.elysiananime.api.anime.service.AniOpusService;
import net.cocotea.elysiananime.api.anime.service.AniSpiderService;
import net.cocotea.elysiananime.common.constant.CharConst;
import net.cocotea.elysiananime.common.constant.RedisKeyConst;
import net.cocotea.elysiananime.common.enums.IsEnum;
import net.cocotea.elysiananime.common.enums.RssStatusEnum;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.common.service.RedisService;
import net.cocotea.elysiananime.properties.DefaultProp;
import net.cocotea.elysiananime.properties.ProxyProp;
import net.cocotea.elysiananime.properties.QbittorrentProp;
import net.cocotea.elysiananime.util.QbApiUtils;
import net.cocotea.elysiananime.util.ResUtils;
import net.cocotea.elysiananime.api.anime.rss.model.MkXmlItem;
import net.cocotea.elysiananime.api.anime.rss.model.QbInfo;
import net.cocotea.elysiananime.util.RuleUtils;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;
import org.sagacity.sqltoy.dao.LightDao;
import org.sagacity.sqltoy.model.EntityQuery;
import org.sagacity.sqltoy.solon.annotation.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.math.BigInteger;
import java.net.Proxy;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static net.cocotea.elysiananime.common.constant.RedisKeyConst.RSS_RESULT_CACHE;

/**
 * 蜜柑rss订阅服务
 *
 * @author CoCoTea
 * @since v1
 */
@Component
public class MiKanRss {
    private static final Logger log = LoggerFactory.getLogger(MiKanRss.class);

    /**
     * 拉取 RSS 的超时时间，避免第三方站点无响应时把接口一起拖住
     */
    private static final int RSS_HTTP_TIMEOUT_MS = 15_000;

    /**
     * 走代理时的超时时间。代理正常时 1~3 秒就返回，这里给短一点，
     * 失败后还要回退直连，不能把两次超时叠加得太久
     */
    private static final int PROXY_HTTP_TIMEOUT_MS = 10_000;

    /**
     * 输入里没有站点信息（纯番剧 ID）时使用的默认蜜柑地址
     */
    private static final String DEFAULT_MIKAN_HOST = "mikanime.tv";

    /**
     * 标题开头的字幕组标记：[组名] 或 【组名】
     */
    private static final Pattern LEADING_GROUP = Pattern.compile("^\\s*(?:\\[[^\\]]*\\]|【[^】]*】)\\s*");

    @Inject
    private DefaultProp defaultProp;

    @Inject
    private ProxyProp proxyProp;

    @Inject
    private QbApiUtils qbApiUtils;

    @Inject
    private QbittorrentProp qbittorrentProp;

    @Inject
    private AniOpusService aniOpusService;

    @Inject
    private AniSpiderService aniSpiderService;

    @Inject
    private ResUtils resUtils;

    @Inject
    private RedisService redisService;

    @Inject
    private MediaScanner mediaScanner;

    @Db
    private LightDao lightDao;

    /**
     * 保存并订阅rss
     */
    public void requestRss(String rssUrl, AniOpus opus) {
        String dir = resUtils.findASS(2) + opus.getNameCn() + CharConst.LEFT_LINE;
        List<RenameInfo> list;
        try {
            list = getRenames(rssUrl, opus);
        } catch (BusinessException e) {
            log.error("requestRss >>>>> 获取 RSS 资源失败，作品：{}，错误：{}", opus.getNameCn(), e.getErrorMsg());
            return;
        }

        for (RenameInfo renameInfo : list) {
            boolean existRes = resUtils.exist(opus.getNameCn(), renameInfo.getRename());
            if (!existRes) {
                log.info("requestRss >>>>> saveDir={}", dir);
                String added = qbApiUtils.addNewTorrent(renameInfo.getEnclosureUrl(), dir, renameInfo.getRename());
                log.info("requestRss >>>>> {}下载请求完成，响应消息：{}", opus.getNameCn(), added);
            } else {
                log.warn("requestRss >>>>> 《{}》资源已存在,rename：{},title：{}",
                        opus.getNameCn(),
                        renameInfo.getRename(),
                        renameInfo.getTitle()
                );
            }
        }
    }

    private void doRemoveResourceIfExist(String opusDir) {
        JSONArray list = qbApiUtils.info("all");
        for (Object obj : list) {
            QbInfo qbInfo = BeanUtil.toBean(obj, QbInfo.class);

            File resFile = FileUtil.file(qbInfo.getContentPath());
            File dirFile = FileUtil.file(opusDir);
            log.info("doRemoveResourceIfExist >>>>> resFile:{},dirFile:{}", resFile.getPath(), dirFile.getPath());
            if (!resFile.getPath().startsWith(dirFile.getPath())) {
                continue;
            }

            // 暂停
            qbApiUtils.pause(qbInfo.getHash());
            // 移除
            qbApiUtils.delete(qbInfo.getHash(), true);
        }

        ThreadUtil.sleep(5, TimeUnit.SECONDS);
        File[] ls = FileUtil.ls(opusDir);
        for (File f : ls) {
            FileUtil.del(f);
        }
    }

    public List<RenameInfo> getRenames(AniRssDTO aniRssDTO) throws BusinessException {
        AniOpus opus = aniOpusService.loadById(aniRssDTO.getId());
        if (opus == null) {
            throw new BusinessException("作品不存在或已被删除");
        }
        // rss订阅配置参数
        opus.setRssUrl(aniRssDTO.getRssUrl());
        opus.setRssLevelIndex(aniRssDTO.getRssLevelIndex());
        opus.setRssFileType(aniRssDTO.getRssFileType());
        opus.setRssOnlyMark(aniRssDTO.getRssOnlyMark());
        if (StrUtil.isNotBlank(aniRssDTO.getRssExcludeRes())) {
            opus.setRssExcludeRes(aniRssDTO.getRssExcludeRes());
        }
        // 预览不要求资源目录已存在，首次订阅前也能看到重命名结果
        return getRenames(aniRssDTO.getRssUrl(), opus, false);
    }

    public List<RenameInfo> getRenames(String rssUrl, AniOpus opus) throws BusinessException {
        return getRenames(rssUrl, opus, true);
    }

    private List<RenameInfo> getRenames(String rssUrl, AniOpus opus, boolean requireDir) throws BusinessException {
        String cacheKey = StrUtil.format(RSS_RESULT_CACHE, rssUrl);
        String cacheContent = redisService.get(cacheKey);
        String result = cacheContent;
        if (StrUtil.isBlank(result)) {
            result = fetchRssContent(rssUrl);
        }

        log.debug("订阅地址返回结果，result：{}", result);
        List<MkXmlItem> mkXmlItemList = parseXmlItems(result);
        if (StrUtil.isBlank(cacheContent)) {
            // 解析成功后再写缓存，避免把错误页面缓存下来
            redisService.saveByHours(cacheKey, result, 2);
        }
        List<RenameInfo> renameInfoList = new ArrayList<>();

        int levelIndex = opus.getRssLevelIndex() == null ? 0 : opus.getRssLevelIndex();
        String fileType = StrUtil.blankToDefault(opus.getRssFileType(), "mp4");

        for (MkXmlItem mkXmlItem : mkXmlItemList) {
            String title = mkXmlItem.getTitle();
            if (StrUtil.isBlank(title)) {
                continue;
            }
            // 是标识的资源
            boolean remarkRes = RuleUtils.isRemarkRes(title, opus.getRssOnlyMark());
            if (!remarkRes) {
                log.warn("解析完成 >>>>> 不是标识资源，不进行下载, title={}, mark={}", title, opus.getRssOnlyMark());
                continue;
            }
            if (requireDir && !resUtils.existDir(opus.getNameCn())) {
                log.warn("解析完成 >>>>> 目录不存在,opus：{}", opus.getNameCn());
                continue;
            }
            // 排除的资源
            if (StrUtil.isNotBlank(opus.getRssExcludeRes())) {
                boolean excludeRes = RuleUtils.isExcludeRes(title, opus.getRssExcludeRes());
                if (excludeRes) {
                    log.warn("解析结果 >>>>> 标识为排除的资源，不进行下载, title：{}, mark：{}", title, opus.getRssExcludeRes());
                    continue;
                }
            }
            // 资源是否存在（标题数字不足时跳过该条，避免整个订阅失败）
            String rename;
            try {
                rename = RuleUtils.rename(title, levelIndex, fileType);
            } catch (IndexOutOfBoundsException e) {
                log.warn("解析结果 >>>>> 标题中找不到第 {} 个数字，跳过, title：{}", levelIndex, title);
                continue;
            }

            RenameInfo renameInfo = new RenameInfo()
                    .setRename(rename).setTitle(title).setEnclosureUrl(mkXmlItem.getEnclosureUrl());
            renameInfoList.add(renameInfo);
        }

        return renameInfoList;
    }

    /**
     * 解析rss xml内容
     *
     * @param s xml字符串
     */
    public List<MkXmlItem> doParseXmlItems(String s) {
        Document xml = XmlUtil.parseXml(s);
        NodeList list = xml.getElementsByTagName("item");

        List<MkXmlItem> ls = new ArrayList<>(list.getLength());

        for (int i = 0; i < list.getLength(); i++) {
            Node item = list.item(i);
            NodeList childNodes = item.getChildNodes();
            MkXmlItem mkXmlItem = new MkXmlItem();
            // 查找xml节点信息
            findItemInfo(childNodes, mkXmlItem);
            ls.add(mkXmlItem);
        }

        return ls;
    }

    public void findItemInfo(NodeList nodeList, MkXmlItem mkXmlItem) {
        for (int i = 0; i < nodeList.getLength(); i++) {
            Node item = nodeList.item(i);
            String nodeName = item.getNodeName();
            switch (nodeName) {
                case "guid":
                    mkXmlItem.setGuid(item.getTextContent());
                    break;
                case "link":
                    mkXmlItem.setLink(item.getTextContent());
                    break;
                case "title":
                    mkXmlItem.setTitle(item.getTextContent());
                    break;
                case "description":
                    mkXmlItem.setDescription(item.getTextContent());
                    break;
                case "enclosure":
                    NamedNodeMap map = item.getAttributes();
                    Node lengthNode = map.getNamedItem("length");
                    if (lengthNode != null) {
                        mkXmlItem.setEnclosureLength(lengthNode.getNodeValue());
                    }
                    Node urlNode = map.getNamedItem("url");
                    if (urlNode != null) {
                        mkXmlItem.setEnclosureUrl(urlNode.getNodeValue());
                    }
                    break;
                case "torrent":
                    NodeList list = item.getChildNodes();
                    findBtSource(list, mkXmlItem);
                    break;
            }
        }
    }

    public void findBtSource(NodeList nodeList, MkXmlItem mkXmlItem) {
        for (int i = 0; i < nodeList.getLength(); i++) {
            Node item = nodeList.item(i);
            String nodeName = item.getNodeName();
            switch (nodeName) {
                case "link":
                    mkXmlItem.setTorrentLink(item.getTextContent());
                    break;
                case "contentLength":
                    mkXmlItem.setTorrentContentLength(item.getTextContent());
                    break;
                case "pubDate":
                    mkXmlItem.setTorrentPubDate(item.getTextContent());
                    break;
            }
        }
    }

    /**
     * 获取订阅番剧并下载
     */
    public void doFindRssOpusAndDownload() {
        String methodName = "doFindRssOpusAndDownload >>> ";
        List<AniOpus> aniOpusList = aniOpusService.getRssOpus(RssStatusEnum.SUBSCRIBING.getCode());
        log.info("{}start...opusSize={}", methodName, aniOpusList.size());
        aniOpusList.forEach(opus -> {
            log.info("{}-------->开始下载", opus.getNameCn());
            String rssUrl = opus.getRssUrl();
            try {
                if (StrUtil.isNotBlank(rssUrl)) {
                    log.info("{}rssUrl: {}", methodName, rssUrl);
                    requestRss(rssUrl, opus);
                } else {
                    log.warn("没有订阅地址, opus={}", opus);
                }
            } catch (Exception e) {
                log.error("下载出现异常，作品是:{}, 堆栈信息:{}", opus.getNameCn(), e.getMessage());
            } finally {
                ThreadUtil.sleep(3000L);
            }
        });
    }

    /**
     * 订阅番剧
     *
     * @param aniRssDTO {@link AniRssDTO}
     * @return boolean
     */
    public boolean subscribe(AniRssDTO aniRssDTO) throws BusinessException {
        String baseMsg = "rss[subscribe]";
        log.info(baseMsg.concat("param={}"), aniRssDTO);
        AniOpus opus = aniOpusService.loadById(aniRssDTO.getId());
        if (opus == null) {
            throw new BusinessException("作品不存在或已被删除");
        }
        opus.setHasResource(IsEnum.Y.getCode());
        opus.setRssStatus(RssStatusEnum.SUBSCRIBING.getCode());
        // rss订阅配置参数
        opus.setRssUrl(aniRssDTO.getRssUrl());
        opus.setRssLevelIndex(aniRssDTO.getRssLevelIndex());
        opus.setRssFileType(aniRssDTO.getRssFileType());
        opus.setRssOnlyMark(aniRssDTO.getRssOnlyMark());
        if (StrUtil.isNotBlank(aniRssDTO.getRssExcludeRes())) {
            opus.setRssExcludeRes(aniRssDTO.getRssExcludeRes());
        }
        // 创建订阅资源目录
        String path = resUtils.findASS(2) + opus.getNameCn();
        log.info(baseMsg.concat("path={}"), path);
        FileUtil.mkdir(path);
        // 重新刷新一下rss订阅
        if (StrUtil.isNotBlank(opus.getRssUrl())) {
            ThreadUtil.execAsync(() -> {
                try {
                    // 覆盖更新
                    if (IsEnum.Y.getCode().equals(aniRssDTO.getRssOverride())) {
                        String dir = path + CharConst.LEFT_LINE;
                        File[] files = FileUtil.ls(dir);
                        if (files.length > 0) {
                            doRemoveResourceIfExist(dir);
                        }
                    }
                    requestRss(opus.getRssUrl(), opus);
                } catch (Exception e) {
                    log.error("异步订阅下载失败，作品：{}，错误：{}", opus.getNameCn(), e.getMessage(), e);
                }
            });
        }
        return aniOpusService.update(opus);
    }

    /**
     * rss订阅开关控制
     *
     * @param opusId 作品id
     * @return true
     */
    public boolean closeSubscribe(BigInteger opusId) {
        AniOpus aniOpus = new AniOpus().setId(opusId).setRssStatus(RssStatusEnum.SUBSCRIPTION_COMPLETED.getCode());
        return aniOpusService.update(aniOpus);
    }

    /**
     * 拉取蜜柑的页面或 RSS。
     * <p>
     * 蜜柑主域名已迁到 mikanani.me（mikanime.tv 会 302 过去），该域名在国内直连会被限速：
     * 实测 RSS 要 12 秒以上、番剧页直接超时；走代理 1~3 秒就能返回。
     * 所以配置了代理时优先走代理，但代理本身可能没开、端口不对或容器连不到宿主的 127.0.0.1，
     * 这时要能退回直连——否则会把原本能通的请求也一起弄坏。
     */
    private String httpGet(String url) {
        boolean useProxy = proxyProp.isRssEnabled();
        if (useProxy) {
            try {
                return doHttpGet(url, proxyProp.getProxy(), PROXY_HTTP_TIMEOUT_MS);
            } catch (Exception e) {
                log.warn("蜜柑请求走代理失败，回退直连重试，url={}, proxy={}:{}, error={}",
                        url, proxyProp.getHost(), proxyProp.getPort(), e.getMessage());
            }
        }
        return doHttpGet(url, null, RSS_HTTP_TIMEOUT_MS);
    }

    private String doHttpGet(String url, Proxy proxy, int timeoutMs) {
        HttpRequest request = HttpUtil.createGet(url)
                .setFollowRedirects(true)
                .timeout(timeoutMs);
        if (proxy != null) {
            request.setProxy(proxy);
        }
        return request.execute().body();
    }

    /**
     * 拉取 RSS 内容，网络异常统一转成业务异常，避免前端只看到“系统异常”
     */
    private String fetchRssContent(String rssUrl) throws BusinessException {
        if (StrUtil.isBlank(rssUrl)) {
            throw new BusinessException("RSS 订阅链接为空");
        }
        String result;
        try {
            result = httpGet(rssUrl);
        } catch (Exception e) {
            log.warn("请求RSS地址失败，url={}, error={}", rssUrl, e.getMessage());
            throw new BusinessException("RSS 地址访问失败，请检查链接或网络");
        }
        if (StrUtil.isBlank(result)) {
            throw new BusinessException("RSS 地址没有返回内容，请检查链接是否有效");
        }
        return result;
    }

    private List<MkXmlItem> parseXmlItems(String content) throws BusinessException {
        List<MkXmlItem> items;
        try {
            items = doParseXmlItems(content);
        } catch (Exception e) {
            log.warn("RSS内容解析失败，error={}", e.getMessage());
            throw new BusinessException("RSS 内容解析失败，请确认链接返回的是有效的 RSS");
        }
        if (items.isEmpty()) {
            throw new BusinessException("RSS 内容为空，请确认链接指向有效的番剧订阅");
        }
        return items;
    }

    /**
     * 快速订阅准备：解析输入的番剧链接，自动补齐番剧信息并返回 RSS 解析结果
     * <p>
     * 支持三种输入：蜜柑番剧页（/Home/Bangumi/681）、RSS 链接（带 bangumiId）、纯番剧 ID。
     * 解析不到 Bangumi 条目（冷门番、新番、其它站点的 RSS）时不再直接失败，改用 RSS 标题创建番剧。
     *
     * @param rssUrl 番剧页 / RSS 链接 / 番剧 ID
     * @return {@link QuickSubscribeVO}
     */
    public QuickSubscribeVO quickPrepare(String rssUrl) throws BusinessException {
        if (StrUtil.isBlank(rssUrl)) {
            throw new BusinessException("请粘贴蜜柑番剧链接、RSS 链接，或直接输入番剧 ID");
        }
        String input = rssUrl.trim();
        String bangumiId = extractBangumiId(input);
        String subscribeUrl = resolveRssUrl(input, bangumiId);
        if (StrUtil.isBlank(subscribeUrl)) {
            throw new BusinessException("链接格式有误，请粘贴蜜柑番剧页或 RSS 链接");
        }

        // 先解析 RSS：既用于校验链接有效，也作为解析不到 Bangumi 时的兜底名称来源
        MkXmlDetail detail = doParseMkXmlDetail(subscribeUrl);

        String subjectId = StrUtil.isBlank(bangumiId) ? null : resolveBgmSubjectId(subscribeUrl, bangumiId);
        String source = "bangumi";
        boolean existed = false;
        AniOpus opus = null;
        if (StrUtil.isNotBlank(subjectId)) {
            Map<String, Object> params = new HashMap<>(1);
            params.put("detailUrl", "/subject/" + subjectId);
            opus = lightDao.findOne("ani_opus_findList", params, AniOpus.class);
            existed = opus != null;
            if (!existed) {
                BigInteger opusId = aniSpiderService.addOpusFromBangumi("https://bgm.tv/subject/" + subjectId, IsEnum.N.getCode().intValue());
                opus = aniOpusService.loadById(opusId);
            }
        }
        if (opus == null) {
            source = "rss";
            String[] names = guessOpusName(detail.getChannelTitle(), firstItemTitle(detail));
            String nameCn = names[0];
            if (StrUtil.isBlank(nameCn)) {
                throw new BusinessException("RSS 中没有番剧名称，无法自动创建番剧");
            }
            opus = findOpusByNameCn(nameCn);
            existed = opus != null;
            if (!existed) {
                opus = createOpusFromRssTitle(nameCn, names[1]);
            }
        }
        if (opus == null) {
            throw new BusinessException("番剧信息创建失败，请稍后重试");
        }
        return new QuickSubscribeVO()
                .setOpusId(opus.getId())
                .setNameCn(opus.getNameCn())
                .setNameOriginal(opus.getNameOriginal())
                .setCoverUrl(opus.getCoverUrl())
                .setDetailInfoUrl(opus.getDetailInfoUrl())
                .setExisted(existed)
                .setSource(source)
                .setRssUrl(subscribeUrl)
                .setRssStatus(opus.getRssStatus())
                .setRssLevelIndex(opus.getRssLevelIndex())
                .setRssFileType(opus.getRssFileType())
                .setRssOnlyMark(opus.getRssOnlyMark())
                .setRssExcludeRes(opus.getRssExcludeRes())
                .setDetail(detail);
    }

    /**
     * 从输入中提取番剧 ID：兼容 RSS 链接、番剧页链接与纯数字
     */
    static String extractBangumiId(String input) {
        String text = StrUtil.trimToEmpty(input);
        if (StrUtil.isBlank(text)) {
            return null;
        }
        if (ReUtil.isMatch("^\\d+$", text)) {
            return text;
        }
        String id = ReUtil.get("(?i)[?&]bangumiId=(\\d+)", text, 1);
        if (StrUtil.isNotBlank(id)) {
            return id;
        }
        return ReUtil.get("(?i)/bangumi/(\\d+)", text, 1);
    }

    /**
     * 归一化成可订阅的 RSS 地址；输入是番剧页/纯数字时按站点拼出「全部字幕组」的 RSS
     */
    static String resolveRssUrl(String input, String bangumiId) {
        String text = StrUtil.trimToEmpty(input);
        if (StrUtil.isBlank(bangumiId)) {
            // 没有 bangumiId 就只能当 RSS 链接用（其它站点/自建订阅源）
            return isHttpUrl(text) ? text : "";
        }
        String host = extractHost(text);
        if (ReUtil.contains("(?i)[?&]bangumiId=\\d+", text) && StrUtil.isNotBlank(host)) {
            // 已经是 RSS 链接，保留原字幕组等参数
            return text;
        }
        return "https://" + StrUtil.blankToDefault(host, DEFAULT_MIKAN_HOST) + "/RSS/Bangumi?bangumiId=" + bangumiId;
    }

    private static boolean isHttpUrl(String text) {
        String scheme = extractScheme(text);
        return ("http".equals(scheme) || "https".equals(scheme)) && StrUtil.isNotBlank(extractHost(text));
    }

    private static String extractHost(String text) {
        try {
            String host = URI.create(StrUtil.trimToEmpty(text)).getHost();
            return StrUtil.isBlank(host) ? null : host;
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractScheme(String text) {
        try {
            String scheme = URI.create(StrUtil.trimToEmpty(text)).getScheme();
            return scheme == null ? null : scheme.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从蜜柑番剧页面解析对应的 Bangumi 条目ID；解析不到返回 null，由调用方走 RSS 标题兜底
     */
    private String resolveBgmSubjectId(String rssUrl, String bangumiId) {
        String host = extractHost(rssUrl);
        if (StrUtil.isBlank(host)) {
            return null;
        }
        String pageUrl = "https://" + host + "/Home/Bangumi/" + bangumiId;
        String html;
        try {
            html = httpGet(pageUrl);
        } catch (Exception e) {
            log.warn("quickPrepare >>> 请求蜜柑番剧页面失败，改用 RSS 标题创建番剧, url={}, error={}", pageUrl, e.getMessage());
            return null;
        }
        String subjectId = ReUtil.get("(?i)(?:bgm\\.tv|bangumi\\.tv)/subject/(\\d+)", html, 1);
        if (StrUtil.isBlank(subjectId)) {
            log.info("quickPrepare >>> 蜜柑页面未找到 Bangumi 条目，改用 RSS 标题创建番剧, url={}", pageUrl);
            return null;
        }
        return subjectId;
    }

    private AniOpus findOpusByNameCn(String nameCn) {
        if (StrUtil.isBlank(nameCn)) {
            return null;
        }
        Map<String, Object> params = new HashMap<>(1);
        params.put("nameCn", nameCn);
        return lightDao.findOne("ani_opus_findList", params, AniOpus.class);
    }

    /**
     * 兜底创建番剧：没有 Bangumi 信息，只能写入 RSS 里拿到的名称，封面/简介后续可在管理端补充
     */
    private AniOpus createOpusFromRssTitle(String nameCn, String nameOriginal) {
        AniOpus opus = new AniOpus()
                .setNameCn(StrUtil.subPre(nameCn, 100))
                .setNameOriginal(StrUtil.isBlank(nameOriginal) ? null : StrUtil.subPre(nameOriginal, 100))
                .setDetailInfoUrl("")
                .setRssStatus(RssStatusEnum.UNSUBSCRIBED.getCode())
                .setRssLevelIndex(0)
                .setHasResource(IsEnum.N.getCode())
                .setMediaCount(0)
                .setIsDeleted(IsEnum.N.getCode())
                .setCreateTime(LocalDateTime.now())
                .setUpdateTime(LocalDateTime.now());
        lightDao.save(opus);
        log.info("quickPrepare >>> 按 RSS 标题创建番剧, nameCn={}, nameOriginal={}", nameCn, nameOriginal);
        return opus;
    }

    private static String firstItemTitle(MkXmlDetail detail) {
        if (detail == null || detail.getItemList() == null || detail.getItemList().isEmpty()) {
            return "";
        }
        return StrUtil.nullToEmpty(detail.getItemList().get(0).getTitle());
    }

    /**
     * 从 RSS 频道标题（缺失时退回第一条资源标题）猜测番剧名
     *
     * @return [中文名/主名称, 原名]
     */
    static String[] guessOpusName(String channelTitle, String itemTitle) {
        boolean fromItem = StrUtil.isBlank(channelTitle);
        String text = fromItem ? StrUtil.nullToEmpty(itemTitle) : channelTitle;
        text = stripLeadingGroups(text);
        if (StrUtil.isBlank(text)) {
            text = stripLeadingGroups(StrUtil.nullToEmpty(itemTitle));
            fromItem = true;
        }
        if (fromItem) {
            // 资源标题尾部通常是「 - 12 [1080p]」，去掉带数字的最后一段
            int idx = text.lastIndexOf(" - ");
            if (idx > 0 && ReUtil.contains("\\d", text.substring(idx))) {
                text = text.substring(0, idx);
            }
        }
        text = text.trim();
        if (StrUtil.isBlank(text)) {
            return new String[]{"", ""};
        }
        String[] parts = text.split("\\s+[/／|｜]\\s+", 2);
        String nameCn = parts[0].trim();
        String nameOriginal = parts.length > 1 ? parts[1].trim() : "";
        return new String[]{nameCn, nameOriginal};
    }

    /**
     * 去掉开头的 [字幕组] / 【字幕组】 标记，可能连续多个
     */
    private static String stripLeadingGroups(String text) {
        String result = StrUtil.nullToEmpty(text).trim();
        Matcher matcher = LEADING_GROUP.matcher(result);
        while (matcher.find()) {
            result = result.substring(matcher.end());
            matcher = LEADING_GROUP.matcher(result);
        }
        return result.trim();
    }

    /**
     * 解析资源信息详细
     *
     * @param rssUrl rss地址
     * @return {@link MkXmlDetail}
     */
    public MkXmlDetail doParseMkXmlDetail(String rssUrl) throws BusinessException {
        String content = fetchRssContent(rssUrl);
        List<MkXmlItem> mkXmlItems = parseXmlItems(content);
        // 标题碎片
        List<List<String>> titleFragmentList = new ArrayList<>();
        // 集数索引
        List<List<String>> episodeIndexList = new ArrayList<>();
        for (MkXmlItem item : mkXmlItems) {
            String title = StrUtil.nullToEmpty(item.getTitle());
            String[] split = title.split("[\\[\\]/@#$%^&*()（）【】\\s]");
            List<String> titleFragment = Arrays.stream(split).filter(str -> !str.isEmpty()).collect(Collectors.toList());
            titleFragmentList.add(titleFragment);
            List<String> episodeIndex = ReUtil.findAllGroup0(RegexPool.NUMBERS, title);
            episodeIndexList.add(episodeIndex);
            // 将数字字符高亮显示
            String titleHtml = title;
            List<String> list = ReUtil.findAllGroup0(RegexPool.NUMBERS, titleHtml);
            for (String episodeStr : list) {
                titleHtml = titleHtml.replaceAll(episodeStr, "<span style=\"color:#f38181\">" + episodeStr + "</span>");
            }
            item.setTitle(title);
            item.setTitleHtml(titleHtml);
        }
        return new MkXmlDetail()
                .setChannelTitle(parseChannelTitle(content))
                .setItemList(mkXmlItems)
                .setTitleFragmentList(titleFragmentList)
                .setEpisodeIndexList(episodeIndexList);
    }

    /**
     * 取 RSS 的 channel 标题，解析不到返回空串
     */
    private String parseChannelTitle(String content) {
        try {
            Document xml = XmlUtil.parseXml(content);
            NodeList channels = xml.getElementsByTagName("channel");
            if (channels.getLength() == 0) {
                return "";
            }
            NodeList children = channels.item(0).getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node node = children.item(i);
                if ("title".equals(node.getNodeName())) {
                    return StrUtil.nullToEmpty(node.getTextContent()).trim();
                }
            }
        } catch (Exception e) {
            log.debug("解析 RSS channel 标题失败：{}", e.getMessage());
        }
        return "";
    }

    public JSONObject getRssWorkStatus() {
        return Optional
                .of(redisService.get(RedisKeyConst.RSS_WORKS_STATUS))
                .map(JSONObject::parseObject)
                .orElse(new JSONObject());
    }

    public void doRenameBtV2() {
        String fileSeparator = File.separator;
        JSONArray tasks = new JSONArray();
        // 两组查询各自容错：qB 某一组失败不阻断另一组
        try {
            tasks.fluentAddAll(qbApiUtils.info("completed"));
        } catch (Exception e) {
            log.error("doRenameBtV2 >>>>> 查询 completed 失败：{}", e.getMessage(), e);
        }
        try {
            tasks.fluentAddAll(qbApiUtils.info("seeding"));
        } catch (Exception e) {
            log.error("doRenameBtV2 >>>>> 查询 seeding 失败：{}", e.getMessage(), e);
        }
        if (tasks.isEmpty()) {
            return;
        }
        List<AniOpus> allOpus;
        try {
            allOpus = lightDao.findEntity(AniOpus.class, EntityQuery.create().where("is_deleted = 0"));
        } catch (Exception e) {
            log.warn("doRenameBtV2 >>>>> 加载作品列表失败，仅按名称反查：{}", e.getMessage());
            allOpus = Collections.emptyList();
        }

        for (Object obj : tasks) {
            QbInfo info = BeanUtil.toBean(obj, QbInfo.class);
            log.info("doRenameBtV2 >>>>> QbInfo: {}", info.toString());
            try {
                String contentPath = info.getContentPath();
                File file = new File(contentPath);
                if (!file.exists()) {
                    log.warn("doRenameBtV2 >>>>> 文件未找到，删除下载记录，info: {}", info);
                    qbApiUtils.delete(info.getHash());
                    continue;
                }
                // 用qb工具重命名操作（做种的时候qb占用资源没法外部操作）
                String relativePath = StrUtil.replace(info.getContentPath(), info.getSavePath() + fileSeparator, "");
                String msg = qbApiUtils.renameFile(info.getHash(), info.getName(), relativePath);
                log.info("doRenameBtV2 >>>>> call qb renameFile api, msg: {}", msg);
                // 通知：优先按下载路径归属反查作品，找不到再按保存目录名匹配作品名
                AniOpus aniOpus = resolveOpus(allOpus, contentPath, info.getSavePath());
                // 下载完成后触发该作品的媒体扫描
                if (aniOpus != null) {
                    mediaScanner.scanOpusAsync(aniOpus.getId(), MediaScanner.SOURCE_RSS);
                }

            } catch (Exception ex) {
                log.error("doRenameBtV2 >>>>> 重命名失败，作品：{}，errorMsg：{}", info.getName(), ex.getMessage(), ex);
            }
        }
    }

    /**
     * 按下载路径反查作品：优先用 contentPath 匹配已记录的 media_dir（目录前缀），
     * 找不到再用保存目录最后一级目录名精确匹配 name_cn 兜底。
     * <p>
     * 只靠目录名匹配时，目录改过名、名字有空格/全半角差异就会失配，导致下载完成后不触发扫描。
     */
    private AniOpus resolveOpus(List<AniOpus> allOpus, String contentPath, String savePath) {
        String contentNorm = MediaPathUtils.normalize(contentPath);
        if (StrUtil.isNotBlank(contentNorm) && allOpus != null) {
            AniOpus matched = null;
            String matchedDir = null;
            for (AniOpus opus : allOpus) {
                if (StrUtil.isBlank(opus.getMediaDir())) {
                    continue;
                }
                String dirNorm = MediaPathUtils.normalize(opus.getMediaDir());
                if (StrUtil.isBlank(dirNorm)) {
                    continue;
                }
                boolean inside = contentNorm.equals(dirNorm) || contentNorm.startsWith(dirNorm + "/");
                if (inside && (matchedDir == null || dirNorm.length() > matchedDir.length())) {
                    matched = opus;
                    matchedDir = dirNorm;
                }
            }
            if (matched != null) {
                return matched;
            }
        }
        if (StrUtil.isBlank(savePath)) {
            return null;
        }
        String opusName = FileUtil.file(savePath).getName();
        if (StrUtil.isBlank(opusName)) {
            return null;
        }
        try {
            return aniOpusService.loadByNameCn(opusName);
        } catch (Exception e) {
            log.warn("doRenameBtV2 >>>>> 按名称反查作品失败，name：{}，errorMsg：{}", opusName, e.getMessage());
            return null;
        }
    }

    /**
     * 更新已订阅完成的作品
     */
    public void doCloseSubscribe() {
        aniOpusService.getRssOpus(RssStatusEnum.SUBSCRIBING.getCode())
                .forEach(aniOpus -> {
                    String folder = resUtils.findMediaDir(aniOpus.getNameCn());
                    File[] files = FileUtil.ls(folder);
                    if (files == null) {
                        log.warn("doCloseSubscribe >>> files is null");
                        return;
                    }

                    Map<String, List<AniVideoVO.Media>> medias = aniOpusService.getMedias(files);
                    List<AniVideoVO.Media> mediaList = medias.get("mediaList");
                    boolean equalled = ObjUtil.equal(String.valueOf(mediaList.size()), aniOpus.getEpisodes());
                    log.info("doCloseSubscribe >>> [{}]files: {}/{}, flag: {}", aniOpus.getNameCn(), files.length, aniOpus.getEpisodes(), equalled);

                    if (equalled) {
                        AniOpus updatePO = new AniOpus().setId(aniOpus.getId())
                                .setRssStatus(RssStatusEnum.SUBSCRIPTION_COMPLETED.getCode());
                        boolean updated = aniOpusService.update(updatePO);
                        log.info("doCloseSubscribe >>> 更新RSS状态值[{}]", updated);
                    }
                });
    }

    /**
     * 清除历史下载
     */
    public void clearHistory() {
        if (!defaultProp.getSeedFlag()) {
            JSONArray seeding = qbApiUtils.info("seeding");
            for (Object obj : seeding) {
                QbInfo qbInfo = BeanUtil.toBean(obj, QbInfo.class);
                qbApiUtils.pause(qbInfo.getHash());
            }
        }

        ThreadUtil.sleep(30, TimeUnit.SECONDS);

        // 查找已完成的种子
        JSONArray completed = qbApiUtils.info("completed");
        for (Object obj : completed) {
            QbInfo qbInfo = BeanUtil.toBean(obj, QbInfo.class);
            qbApiUtils.delete(qbInfo.getHash());
        }
    }

    public String addOpusTorrent(AniAddOpusTorrentDTO opusTorrentDTO) throws BusinessException {
        AniOpus aniOpus = aniOpusService.loadById(new BigInteger(opusTorrentDTO.getOpusId()));
        Assert.isFalse(aniOpus == null, () -> new BusinessException("找不到这个作品"));

        String mediaDir = resUtils.findMediaDir(aniOpus.getNameCn());
        if (!FileUtil.exist(mediaDir)) {
            FileUtil.mkdir(mediaDir);
        }

        if (StrUtil.isNotBlank(opusTorrentDTO.getFileType())) {
            String rename = Opt.ofNullable(opusTorrentDTO.getEpisodes())
                    .map(String::valueOf)
                    .orElseGet(() -> aniOpus.getNameCn() + "_RES");
            rename += rename + "." + opusTorrentDTO.getFileType();
            return addTorrent(opusTorrentDTO.getTorrentUrl(), mediaDir, rename);
        }

        return addTorrent(opusTorrentDTO.getTorrentUrl(), mediaDir, null);
    }

    /**
     * 下载器未配置或不可用时转成业务异常，避免前端只看到“系统异常”
     */
    private String addTorrent(String torrentUrl, String mediaDir, String rename) throws BusinessException {
        try {
            return qbApiUtils.addNewTorrent(torrentUrl, mediaDir, rename);
        } catch (IllegalStateException e) {
            throw new BusinessException(e.getMessage());
        }
    }

    public RssCountVO getCounts() {
        // 定义中的数量
        Map<String, Object> params = MapUtil.builder(new HashMap<String, Object>())
                .put("rssStatus", RssStatusEnum.SUBSCRIBING.getCode())
                .build();
        Long subscribing = lightDao.getCount("ani_opus_count", params);
        // 定义完成的数量
        params.replace("rssStatus", RssStatusEnum.SUBSCRIPTION_COMPLETED.getCode());
        Long subscriptionCompleted = lightDao.getCount("ani_opus_count", params);
        return new RssCountVO().setSubscribing(subscribing)
                .setSubscriptionCompleted(subscriptionCompleted);
    }

}
