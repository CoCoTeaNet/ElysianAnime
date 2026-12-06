package net.cocotea.elysiananime.properties;

import cn.hutool.core.util.StrUtil;
import lombok.Data;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;

import java.net.InetSocketAddress;
import java.net.Proxy;

@Data
@Component
public class ProxyProp {

    @Inject("${elysiananime.proxy.enable}")
    private String enable;

    @Inject("${elysiananime.proxy.host}")
    private String host;

    @Inject("${elysiananime.proxy.port}")
    private Integer port;

    /**
     * RSS 订阅是否单独走代理。留空时跟随 {@link #enable}，配置了 true/false 则以它为准。
     * <p>
     * 用于代理只对部分站点生效、或蜜柑直连反而更快时，把 RSS 单独关掉。
     */
    @Inject("${elysiananime.proxy.rss-enable:}")
    private String rssEnable;

    private Proxy proxy;

    public Proxy getProxy() {
        if (proxy == null) {
            proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, port));
        }
        return proxy;
    }

    /**
     * 代理总开关是否打开
     */
    public boolean isEnabled() {
        return "true".equalsIgnoreCase(StrUtil.blankToDefault(enable, "false"));
    }

    /**
     * RSS 订阅（蜜柑）是否走代理：优先看 {@code rss-enable}，没配就跟随总开关
     */
    public boolean isRssEnabled() {
        return "true".equalsIgnoreCase(StrUtil.blankToDefault(rssEnable, StrUtil.blankToDefault(enable, "false")));
    }

}
