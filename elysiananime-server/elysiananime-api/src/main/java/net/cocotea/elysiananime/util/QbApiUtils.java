package net.cocotea.elysiananime.util;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import net.cocotea.elysiananime.common.constant.RedisKeyConst;
import net.cocotea.elysiananime.common.service.RedisService;
import net.cocotea.elysiananime.properties.QbittorrentProp;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * qbittorrent 接口工具类
 * <p></p>
 * <a href="https://github.com/qbittorrent/qBittorrent/wiki/WebUI-API-(qBittorrent-4.1)">qbittorrent api</a>
 *
 * @author CoCoTea
 * @version 2.0.0
 */
@Component
public class QbApiUtils {
    private static final Logger logger = LoggerFactory.getLogger(QbApiUtils.class);

    @Inject
    private QbittorrentProp qbittorrentProp;

    @Inject
    private RedisService redisService;

    /**
     * 连续登录失败后的自动重试退避（毫秒），第 N 次失败后等待对应时长。
     * <p>
     * qBittorrent 4.6+ 默认同一来源 IP 登录失败 5 次就封禁 1 小时（返回 403），
     * 而定时任务每 5 分钟调用一次，持续失败会陷入「被封 → 重试 → 继续被封」的死循环。
     * 所以这里主动降频：4 次以内不会触发 qB 的封禁阈值。
     */
    private static final long[] LOGIN_BACKOFF_MS = {15 * 60_000L, 60 * 60_000L, 6 * 3600_000L};

    /**
     * 连续登录失败达到该次数后停止自动重试，需人工处理后重启服务恢复
     */
    private static final int LOGIN_MAX_FAIL_COUNT = 4;

    /**
     * 禁止登录请求的截止时间（毫秒）；0 表示正常，Long.MAX_VALUE 表示需人工介入
     */
    private volatile long loginBlockedUntil = 0;

    private volatile int loginFailCount = 0;

    private volatile String lastLoginFailMsg;

    /**
     * qB 5.0 起 pause 接口改名为 stop；null 表示尚未探测
     */
    private volatile Boolean stopEndpointSupported;

    /**
     * qb登录
     *
     * @return cookie
     */
    public String login() {
        checkLoginCooldown();
        String url = qbittorrentProp.getDomain().concat("/api/v2/auth/login");
        JSONObject params = new JSONObject()
                .fluentPut("username", qbittorrentProp.getUsername())
                .fluentPut("password", qbittorrentProp.getPassword());
        HttpResponse response;
        try {
            response = HttpRequest.post(url).form(params).timeout(30000).execute();
        } catch (Exception e) {
            logger.warn("qbApi[login]请求失败，url={}，错误={}", url, e.getMessage());
            // 连接层失败不算认证失败（不会触发 qB 封禁），短暂退避避免请求风暴
            this.loginBlockedUntil = System.currentTimeMillis() + 60_000L;
            throw new IllegalStateException("qBittorrent 连接失败，请检查下载器配置");
        }
        int status = response.getStatus();
        String body = StrUtil.trimToEmpty(response.body());
        String cookie = response.header("set-cookie");
        logger.info("qbApi[login]status={} cookie={} body={}", status,
                StrUtil.blankToDefault(cookie, "null"), StrUtil.maxLength(body, 120));
        if (StrUtil.isNotBlank(cookie)) {
            // 4.x：200 + Ok. + SID=...；5.2+：204 + QBT_SID_<port>=...
            resetLoginCooldown();
            return cookie;
        }
        String message;
        boolean banned = false;
        if (status == 403 || StrUtil.containsIgnoreCase(body, "banned")) {
            banned = true;
            message = "qBittorrent 已封禁当前 IP（登录失败次数过多），请重启 qBittorrent 后检查凭据";
        } else if (status == 401 || StrUtil.containsIgnoreCase(body, "Fails.")) {
            message = "qBittorrent 用户名或密码错误，请检查 app.yml 的 qb 配置";
        } else if (status == 200 || status == 204) {
            message = "qBittorrent 登录未返回会话（可能开启了免认证/白名单），请检查 WebUI 认证设置";
        } else {
            message = "qBittorrent 登录失败，HTTP " + status;
        }
        throw loginFailed(message, banned);
    }

    /**
     * 记录一次登录失败并计算下次允许尝试的时间
     */
    private IllegalStateException loginFailed(String message, boolean banned) {
        long now = System.currentTimeMillis();
        this.lastLoginFailMsg = message;
        if (banned) {
            // qB 默认封禁 1 小时，期间不再重试，避免续封
            this.loginBlockedUntil = now + 3600_000L;
            return new IllegalStateException(message);
        }
        this.loginFailCount++;
        if (this.loginFailCount >= LOGIN_MAX_FAIL_COUNT) {
            this.loginBlockedUntil = Long.MAX_VALUE;
            message = message + "；已连续失败 " + this.loginFailCount + " 次，暂停自动重试，处理后可重启服务恢复";
        } else {
            long backoff = LOGIN_BACKOFF_MS[Math.min(this.loginFailCount - 1, LOGIN_BACKOFF_MS.length - 1)];
            this.loginBlockedUntil = now + backoff;
            message = message + "；" + (backoff / 60_000L) + " 分钟后才会再次尝试登录";
        }
        return new IllegalStateException(message);
    }

    private void resetLoginCooldown() {
        this.loginBlockedUntil = 0;
        this.loginFailCount = 0;
        this.lastLoginFailMsg = null;
    }

    private void checkLoginCooldown() {
        long now = System.currentTimeMillis();
        if (this.loginBlockedUntil == 0 || now >= this.loginBlockedUntil) {
            return;
        }
        String msg = StrUtil.blankToDefault(this.lastLoginFailMsg, "qBittorrent 登录失败");
        if (this.loginBlockedUntil == Long.MAX_VALUE) {
            throw new IllegalStateException(msg + "；已暂停自动登录重试，处理后可重启服务恢复");
        }
        throw new IllegalStateException(msg + "；登录重试已暂停，约 "
                + ((this.loginBlockedUntil - now) / 1000L + 1) + " 秒后恢复");
    }

    private String forbiddenText() {
        return StrUtil.blankToDefault(qbittorrentProp.getForbidden(), "Forbidden");
    }

    /**
     * 获取登录票据
     *
     * @return cookie
     */
    public String getCookie() {
        String baseMsg = "qbApi[getCookie]";
        String cookie = redisService.get(RedisKeyConst.QB_COOKIE);
        if (StrUtil.isBlank(cookie)) {
            cookie = login();
            redisService.saveByHours(RedisKeyConst.QB_COOKIE, cookie, 24);
        } else {
            // 测试cookie是否有效
            String url = qbittorrentProp.getDomain().concat("/api/v2/torrents/info?filter=seeding&sort=ratio");
            HttpResponse response;
            try {
                response = HttpUtil.createGet(url).header("cookie", cookie).execute();
            } catch (Exception e) {
                logger.warn("{}校验票据失败，错误={}", baseMsg, e.getMessage());
                throw new IllegalStateException("qBittorrent 连接失败，请检查下载器配置");
            }
            String body = response.body();
            logger.debug("{}测试是否cookie是否有效,status={},body={}", baseMsg, response.getStatus(), body);
            // 4.x 凭证失效返回 403 Forbidden（body 为 Forbidden），5.x 同样以 403 表示未认证
            if (response.getStatus() == 403 || StrUtil.equals(StrUtil.trim(body), forbiddenText())) {
                logger.warn("{}票据失效，重新登录", baseMsg);
                cookie = login();
                redisService.saveByHours(RedisKeyConst.QB_COOKIE, cookie, 24);
            }
        }
        String sid = cookie.split(";")[0];
        logger.info("{}sid={}", baseMsg, sid);
        return sid;
    }

    /**
     * 添加下载种子
     *
     * @param btUrl    种子链接
     * @param savePath 保存路径
     * @return 响应信息
     */
    public String addNewTorrent(String btUrl, String savePath, String rename) {
        String baseMsg = "qbApi[addNewTorrent]";
        String cookie = getCookie();
        String url = qbittorrentProp.getDomain().concat("/api/v2/torrents/add");

        JSONObject params = new JSONObject()
                .fluentPut("urls", btUrl)
                .fluentPut("savepath", savePath)
                .fluentPut("category", qbittorrentProp.getCategory())
                .fluentPut("rename", rename);

        logger.info(baseMsg.concat("cookie={}"), cookie);
        logger.info(baseMsg.concat("params={}"), params);

        HttpResponse response = HttpUtil.createPost(url)
                .header("cookie", cookie)
                .header("Content-Type", "multipart/form-data; boundary=---------------------------6688794727912")
                .header("Content-Length", "length")
                .form(params)
                .execute();
        return response.body();
    }

    /**
     * 获取种子下载列表
     *
     * @param filter 状态过滤
     * @return 响应信息
     */
    public JSONArray info(String filter) {
        String url = qbittorrentProp.getDomain()
                .concat("/api/v2/torrents/info?filter=" + filter + "&sort=ratio&category=")
                .concat(qbittorrentProp.getCategory());
        String body = HttpUtil.createGet(url).header("cookie", getCookie()).execute().body();
        logger.debug("qbApi[info]body={}", body);
        if (StrUtil.isNotBlank(body)) {
            return JSONObject.parseObject(body, JSONArray.class);
        } else {
            return new JSONArray();
        }
    }

    /**
     * 暂停种子下载
     *
     * @param hashes 哈希列表，多个用 | 隔离
     * @return 响应信息
     */
    public String pause(String hashes) {
        String baseUrl = qbittorrentProp.getDomain();
        String cookie = getCookie();
        JSONObject params = new JSONObject().fluentPut("hashes", hashes);
        // qB 5.0 起 pause 改名为 stop，优先走新接口，404 说明是旧版本再回退
        if (!Boolean.FALSE.equals(stopEndpointSupported)) {
            HttpResponse response = HttpUtil
                    .createPost(baseUrl.concat("/api/v2/torrents/stop"))
                    .header("cookie", cookie)
                    .form(params)
                    .execute();
            if (response.getStatus() != 404) {
                stopEndpointSupported = true;
                return response.body();
            }
            stopEndpointSupported = false;
        }
        return HttpUtil
                .createPost(baseUrl.concat("/api/v2/torrents/pause"))
                .header("cookie", cookie)
                .form(params)
                .execute()
                .body();
    }

    /**
     * 删除下载记录，不删除文件
     *
     * @param hashes 哈希列表，多个用 | 隔离
     * @return 响应信息
     */
    public String delete(String hashes) {
        return delete(hashes, false);
    }

    /**
     * 删除下载记录
     *
     * @param hashes      哈希列表，多个用 | 隔离
     * @param deleteFiles true表示删除文件
     * @return 响应信息
     */
    public String delete(String hashes, boolean deleteFiles) {
        String url = qbittorrentProp.getDomain().concat("/api/v2/torrents/delete");
        return HttpUtil
                .createPost(url)
                .header("cookie", getCookie())
                .form(new JSONObject().fluentPut("hashes", hashes).fluentPut("deleteFiles", deleteFiles))
                .execute()
                .body();
    }

    /**
     * bt种子重命名
     *
     * @param hash 种子哈希
     * @param name 新名称
     * @return 响应信息
     */
    public String rename(String hash, String name) {
        String url = qbittorrentProp.getDomain().concat("/api/v2/torrents/rename");
        return HttpUtil
                .createPost(url)
                .header("cookie", getCookie())
                .form(new JSONObject().fluentPut("hash", hash).fluentPut("name", name))
                .execute()
                .body();
    }

    /**
     * 重命名文件
     *
     * @param hash    种子哈希
     * @param newPath 新路径
     * @param oldPath 旧路径
     * @return 响应信息
     */
    public String renameFile(String hash, String newPath, String oldPath) {
        String url = qbittorrentProp.getDomain().concat("/api/v2/torrents/renameFile");

        logger.info("renameFile >>>>> hash={}, newPath={}, oldPath={}", hash, newPath, oldPath);

        return HttpUtil.createPost(url)
                .header("cookie", getCookie())
                .form(new JSONObject().fluentPut("hash", hash).fluentPut("newPath", newPath).fluentPut("oldPath", oldPath))
                .execute()
                .body();
    }

}
