package net.cocotea.elysiananime.properties;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 代理开关与 RSS 子开关的组合语义，纯逻辑不依赖网络
 */
class ProxyPropRssTest {

    private ProxyProp prop(String enable, String rssEnable) {
        ProxyProp prop = new ProxyProp();
        prop.setEnable(enable);
        prop.setRssEnable(rssEnable);
        return prop;
    }

    @Test
    void rssFollowsGlobalSwitchWhenNotConfigured() {
        assertTrue(prop("true", null).isRssEnabled(), "总开关打开时 RSS 默认跟随走代理");
        assertTrue(prop("true", "").isRssEnabled(), "空字符串同样视为未配置");
        assertFalse(prop("false", null).isRssEnabled(), "总开关关闭时 RSS 直连");
    }

    @Test
    void rssSwitchOverridesGlobalSwitch() {
        assertFalse(prop("true", "false").isRssEnabled(), "RSS 可单独关掉，即使代理全局开启");
        assertTrue(prop("false", "true").isRssEnabled(), "RSS 可单独打开，即使代理全局关闭");
    }

    @Test
    void globalSwitchIsCaseInsensitiveAndSafeWhenMissing() {
        assertTrue(prop("TRUE", null).isEnabled());
        assertFalse(prop(null, null).isEnabled(), "未配置时不应抛异常");
        assertFalse(prop("", "false").isRssEnabled(), "两个都为空时按直连处理");
    }
}
