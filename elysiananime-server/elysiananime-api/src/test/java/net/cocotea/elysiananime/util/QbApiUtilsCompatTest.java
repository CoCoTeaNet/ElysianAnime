package net.cocotea.elysiananime.util;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.cocotea.elysiananime.common.constant.RedisKeyConst;
import net.cocotea.elysiananime.common.service.RedisService;
import net.cocotea.elysiananime.properties.QbittorrentProp;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * qBittorrent 登录兼容与失败退避的本地 mock 测试（不依赖真实 qB 服务）
 */
public class QbApiUtilsCompatTest {

    private static HttpServer server;
    private static String domain;

    private static volatile int loginStatus;
    private static volatile String loginBody;
    private static volatile String loginCookie;
    private static volatile int infoStatus;
    private static volatile String infoBody;
    private static volatile int stopStatus;
    private static volatile int pauseStatus;

    private static final List<String> paths = new CopyOnWriteArrayList<>();
    private static final Map<String, String> redisStore = new HashMap<>();

    @BeforeClass
    public static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", QbApiUtilsCompatTest::handle);
        server.start();
        domain = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterClass
    public static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        paths.add(path);
        exchange.getRequestBody().readAllBytes();
        try {
            switch (path) {
                case "/api/v2/auth/login":
                    if (loginCookie != null) {
                        exchange.getResponseHeaders().add("Set-Cookie", loginCookie);
                    }
                    send(exchange, loginStatus, loginBody);
                    break;
                case "/api/v2/torrents/info":
                    send(exchange, infoStatus, infoBody);
                    break;
                case "/api/v2/torrents/stop":
                    send(exchange, stopStatus, "");
                    break;
                case "/api/v2/torrents/pause":
                    send(exchange, pauseStatus, "");
                    break;
                default:
                    send(exchange, 404, "page not found");
            }
        } finally {
            exchange.close();
        }
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        if (status == 204) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Before
    public void reset() {
        loginStatus = 200;
        loginBody = "Ok.";
        loginCookie = null;
        infoStatus = 200;
        infoBody = "[]";
        stopStatus = 200;
        pauseStatus = 200;
        paths.clear();
        redisStore.clear();
    }

    private QbApiUtils newUtils() throws Exception {
        QbApiUtils utils = new QbApiUtils();
        QbittorrentProp prop = new QbittorrentProp();
        prop.setDomain(domain);
        prop.setUsername("elysiananime");
        prop.setPassword("secret");
        Field propField = QbApiUtils.class.getDeclaredField("qbittorrentProp");
        propField.setAccessible(true);
        propField.set(utils, prop);
        Field redisField = QbApiUtils.class.getDeclaredField("redisService");
        redisField.setAccessible(true);
        redisField.set(utils, mockRedis());
        return utils;
    }

    private RedisService mockRedis() {
        return (RedisService) Proxy.newProxyInstance(
                QbApiUtilsCompatTest.class.getClassLoader(),
                new Class[]{RedisService.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "get":
                            return redisStore.get(String.valueOf(args[0]));
                        case "saveByHours":
                            redisStore.put((String) args[0], (String) args[1]);
                            return null;
                        default:
                            return null;
                    }
                });
    }

    private long countPath(String path) {
        return paths.stream().filter(path::equals).count();
    }

    @Test
    public void loginWorksWithQb4x() throws Exception {
        loginStatus = 200;
        loginBody = "Ok.";
        loginCookie = "SID=abc123; HttpOnly; SameSite=Strict; path=/";
        String cookie = newUtils().login();
        assertTrue(cookie.contains("SID=abc123"));
    }

    @Test
    public void loginWorksWithQb52() throws Exception {
        loginStatus = 204;
        loginBody = "";
        loginCookie = "QBT_SID_8080=xyz789; HttpOnly; SameSite=Strict; path=/";
        String cookie = newUtils().login();
        assertTrue(cookie.contains("QBT_SID_8080=xyz789"));
    }

    @Test
    public void wrongPasswordBacksOff() throws Exception {
        loginStatus = 200;
        loginBody = "Fails.";
        QbApiUtils utils = newUtils();
        try {
            utils.login();
            fail("应抛出登录失败");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("用户名或密码错误"));
        }
        assertEquals(1, countPath("/api/v2/auth/login"));

        // 退避期内再次调用不应真的再请求 qB（避免凑满 5 次触发封禁）
        try {
            utils.login();
            fail("应处于退避期");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("暂停"));
        }
        assertEquals(1, countPath("/api/v2/auth/login"));
    }

    @Test
    public void bannedIsReportedAndPausesRetry() throws Exception {
        loginStatus = 403;
        loginBody = "Your IP address has been banned after too many failed authentication attempts.";
        QbApiUtils utils = newUtils();
        try {
            utils.login();
            fail("应抛出封禁提示");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("封禁"));
        }
        try {
            utils.login();
            fail("封禁期应暂停重试");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("暂停"));
        }
        assertEquals(1, countPath("/api/v2/auth/login"));
    }

    @Test
    public void noCookieSuccessMeansNoAuthPath() throws Exception {
        loginStatus = 200;
        loginBody = "Ok.";
        loginCookie = null;
        try {
            newUtils().login();
            fail("无 cookie 应给出明确提示");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("未返回会话"));
        }
    }

    @Test
    public void pauseUsesStopEndpointForQb5() throws Exception {
        redisStore.put(RedisKeyConst.QB_COOKIE, "SID=ok");
        QbApiUtils utils = newUtils();
        utils.pause("hash1");
        assertEquals(1, countPath("/api/v2/torrents/stop"));
        assertEquals(0, countPath("/api/v2/torrents/pause"));
    }

    @Test
    public void pauseFallsBackToOldEndpointOn404() throws Exception {
        redisStore.put(RedisKeyConst.QB_COOKIE, "SID=ok");
        stopStatus = 404;
        pauseStatus = 200;
        QbApiUtils utils = newUtils();
        utils.pause("hash1");
        assertEquals(1, countPath("/api/v2/torrents/stop"));
        assertEquals(1, countPath("/api/v2/torrents/pause"));

        // 已探测到旧版本，后续直接走旧接口
        paths.clear();
        utils.pause("hash2");
        assertEquals(0, countPath("/api/v2/torrents/stop"));
        assertEquals(1, countPath("/api/v2/torrents/pause"));
    }

    @Test
    public void reloginOnForbiddenRefreshesCachedCookie() throws Exception {
        redisStore.put(RedisKeyConst.QB_COOKIE, "SID=old");
        infoStatus = 403;
        infoBody = "Forbidden";
        loginStatus = 204;
        loginBody = "";
        loginCookie = "QBT_SID_8080=newSid; HttpOnly; path=/";
        String sid = newUtils().getCookie();
        assertEquals("QBT_SID_8080=newSid", sid);
        assertEquals("QBT_SID_8080=newSid; HttpOnly; path=/", redisStore.get(RedisKeyConst.QB_COOKIE));
    }
}
