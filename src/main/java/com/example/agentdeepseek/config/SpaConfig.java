package com.example.agentdeepseek.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * SPA 路由与静态资源：v3 是唯一前端，产物挂在子路径 {@code /v3/}，
 * 根路径与旧版 SPA 路由统一 302 过去（兼容旧书签与 Electron 的根地址启动）。
 *
 * <h3>为什么 v3 不直接挂在 /</h3>
 * <p>v3 的 Vite 配置是 {@code base: './'}（产物里写的是 {@code ./assets/xxx.js}），
 * 依赖「当前 URL 以目录结尾」来解析相对路径。挂在 {@code /v3/} 下时 {@code ./assets/}
 * 解析成 {@code /v3/assets/} 是正确的；若让 {@code /} 直接 forward 到 v3 的 index.html，
 * 浏览器地址栏仍是 {@code /}，相对路径会变成 {@code /assets/}（根目录没有该文件）
 * → 全 404 白屏。所以根路径必须用 <b>302</b> 而不是 forward：浏览器会真正走到
 * {@code /v3/}，相对路径基准才正确。</p>
 *
 * <h3>历史</h3>
 * <p>4.x 之前这里并存两套产物：经典版（v2）在 {@code classpath:/static/} 挂 {@code /}，
 * v3 在 {@code classpath:/v3-static/} 挂 {@code /v3/}，用户靠 localStorage 的
 * {@code cc.uiVersion} 选择。v3 稳定后经典版已删除，只剩 v3。</p>
 */
@Configuration
public class SpaConfig implements WebMvcConfigurer {

    /** v3 产物的 classpath 位置 */
    private static final String V3_RESOURCE_LOCATION = "classpath:/v3-static/";

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        /*
         * /v3/** -> classpath:/v3-static/
         * 只负责真正的静态文件（index.html、assets/*.js、assets/*.css）。
         * 路由类请求（/v3、/v3/）由下面的 ViewController 处理 —— Spring 的
         * RequestMappingHandlerMapping（order 0）优先于 ResourceHandler
         * （order Integer.MAX_VALUE-1），不会被这条抢走。
         */
        registry.addResourceHandler("/v3/**").addResourceLocations(V3_RESOURCE_LOCATION);
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        /*
         * v3 入口必须两条规则，缺一不可：
         *
         *   /v3  -> 302 /v3/
         *     无尾斜杠时相对路径会解析错（见类注释），先把斜杠补上。
         *
         *   /v3/ -> forward:/v3/index.html
         *     v3 用 hash 路由（#/chat），服务器只需在任何 /v3/ 请求上返回入口 HTML。
         */
        registry.addRedirectViewController("/v3", "/v3/");
        registry.addViewController("/v3/").setViewName("forward:/v3/index.html");

        /*
         * 根路径 + 旧版 SPA 路由统一 302 到 /v3/：
         *   · Electron 的 BACKEND_URL 仍是 http://127.0.0.1:8084（根），
         *     loadURL 会自动跟随这条 302 进 v3，壳层无需改启动地址；
         *   · 旧书签 /#/chat、/chat-assistant 等也能落到新版首页，不出现 404。
         *
         * /{path} 模板只匹配「不含点号」的单段路径：
         *   /assets/x.js、/v3/**、/api/** 都是多段或含点，不会被它抢走；
         *   /swagger-ui.html 含点，同样不受影响。
         */
        registry.addRedirectViewController("/", "/v3/");
        registry.addRedirectViewController("/{path:[a-zA-Z0-9\\-]+}", "/v3/");
    }
}
