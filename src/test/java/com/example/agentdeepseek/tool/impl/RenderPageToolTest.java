package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.asset.model.vo.FileAssetVO;
import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.tool.service.impl.ToolDetailServiceImpl;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * render_page 工具测试：schema、参数校验、落资产与引用登记、标题清洗、失败路径、展示元数据。
 *
 * <p>FileAssetService 用动态代理做「只实现用到的方法」的门面（未模拟的方法直接抛错，
 * 避免默默返回 null 掩盖调用），不碰磁盘与数据库。</p>
 */
class RenderPageToolTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** saveLocalBytes 收到的实参（按调用顺序） */
    private final List<Object[]> saves = new ArrayList<>();
    /** linkToMessage 收到的实参 */
    private final List<Object[]> links = new ArrayList<>();
    private boolean failOnSave = false;
    private long nextAssetId = 900L;
    private FileAssetService assetService;

    @BeforeEach
    void setUp() {
        assetService = (FileAssetService) Proxy.newProxyInstance(
                FileAssetService.class.getClassLoader(),
                new Class<?>[]{FileAssetService.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "saveLocalBytes": {
                            if (failOnSave) {
                                throw new IllegalStateException("磁盘写失败");
                            }
                            saves.add(args);
                            FileAssetVO vo = new FileAssetVO();
                            vo.setId(nextAssetId);
                            return vo;
                        }
                        case "linkToMessage": {
                            links.add(args);
                            return 1;
                        }
                        case "toString":
                            return "StubFileAssetService";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException("本用例未模拟该方法: " + method.getName());
                    }
                });
    }

    @AfterEach
    void tearDown() {
        ToolContext.clear();
    }

    private RenderPageTool newTool() {
        return new RenderPageTool(mapper, assetService);
    }

    private ObjectNode args(String title, String html) {
        ObjectNode node = mapper.createObjectNode();
        if (title != null) {
            node.put("title", title);
        }
        if (html != null) {
            node.put("html", html);
        }
        return node;
    }

    @Test
    @DisplayName("schema：title / html 必填，描述写明引用写法与宿主能力")
    void exposesSchema() {
        RenderPageTool tool = newTool();
        assertEquals("render_page", tool.getName());

        JsonNode params = tool.getParameters();
        JsonNode required = params.path("required");
        assertEquals("title", required.path(0).asText());
        assertEquals("html", required.path(1).asText());
        assertTrue(params.path("properties").has("title"));
        assertTrue(params.path("properties").has("html"));
        assertTrue(params.path("properties").has("caption"));
        assertFalse(params.path("properties").has("height"), "未使用的 height 参数不应出现在 schema 里");

        String desc = tool.getDescription();
        assertTrue(desc.contains("cc-page:"), "描述必须告诉模型怎么把页面写进正文");
        assertTrue(desc.contains("window.cc."), "描述必须列出可调用的宿主能力");
    }

    @Test
    @DisplayName("校验：缺 title / html、超大 html 都直接拒绝，不写资产")
    void validatesArguments() {
        ToolContext.set("auto", 7L, "code_assistant", 42L);
        RenderPageTool tool = newTool();

        assertTrue(tool.execute(args("", "<div>x</div>")).contains("参数缺失"));
        assertTrue(tool.execute(args("标题", "")).contains("参数缺失"));

        String huge = "a".repeat(RenderPageTool.MAX_HTML_BYTES + 1);
        assertTrue(tool.execute(args("标题", huge)).contains("参数错误"));
        assertTrue(saves.isEmpty(), "被拒绝的调用不能写资产");

        ToolContext.clear();
        assertTrue(tool.execute(args("标题", "<div>x</div>")).contains("不可用"));
    }

    @Test
    @DisplayName("成功：落本地 text/html 资产、登记会话引用、返回引用片段")
    void savesAssetAndReturnsReference() {
        ToolContext.set("auto", 7L, "code_assistant", 42L);

        String out = newTool().execute(args("调用趋势", "<div>hi</div>"));

        assertEquals(1, saves.size());
        Object[] saved = saves.get(0);
        assertTrue(String.valueOf(saved[1]).endsWith(".html"), "文件名应以 .html 结尾");
        assertEquals(42L, ((Number) saved[2]).longValue());
        assertEquals("text/html", saved[3]);
        assertEquals("render_page", saved[4]);

        assertTrue(out.contains("![调用趋势](cc-page:900)"), out);

        assertEquals(1, links.size());
        Object[] link = links.get(0);
        assertEquals(List.of(900L), link[0]);
        assertEquals(42L, ((Number) link[1]).longValue());
        assertEquals(7L, ((Number) link[2]).longValue());
    }

    @Test
    @DisplayName("没有会话上下文时仍生成页面，只是不登记引用")
    void worksWithoutConversation() {
        ToolContext.set("auto", null, "code_assistant", 42L);

        String out = newTool().execute(args("无会话", "<div>x</div>"));

        assertTrue(out.contains("cc-page:900"), out);
        assertEquals(1, saves.size());
        assertTrue(links.isEmpty(), "没有会话就不该登记引用");
    }

    @Test
    @DisplayName("标题里的方括号 / 圆括号不会破坏引用示例")
    void sanitizesTitleInReferenceSnippet() {
        ToolContext.set("auto", 7L, "code_assistant", 42L);

        String out = newTool().execute(args("a]b(c)", "<div>x</div>"));

        assertTrue(out.contains("![a】b（c）](cc-page:900)"), out);
        assertFalse(out.contains("![a]b(c)]"), "返回文本里不能出现会打断 markdown 的方括号示例");
        assertEquals("a】b（c）", RenderPageTool.markdownSafeTitle("a]b(c)"));
        assertEquals("", RenderPageTool.markdownSafeTitle(null));
    }

    @Test
    @DisplayName("safeFilename：清洗非法字符、空标题兜底、超长截断")
    void safeFilename() {
        assertEquals("a_b_c_.html", RenderPageTool.safeFilename("a/b:c*"));
        assertEquals("page.html", RenderPageTool.safeFilename("   "));
        String longName = RenderPageTool.safeFilename("x".repeat(200));
        assertTrue(longName.length() <= 60 + ".html".length());
        assertTrue(longName.endsWith(".html"));
    }

    @Test
    @DisplayName("落盘失败：返回错误文案而不是抛异常")
    void returnsErrorWhenSaveFails() {
        ToolContext.set("auto", 7L, "code_assistant", 42L);
        failOnSave = true;

        String out = newTool().execute(args("标题", "<div>x</div>"));

        assertTrue(out.startsWith("【生成失败】"), out);
        assertTrue(links.isEmpty());
    }

    @Test
    @DisplayName("展示元数据：动作 / 目标 / 摘要（caption 有则用） / 体积")
    void metaExposesRenderInfo() {
        ToolDetailServiceImpl detail = new ToolDetailServiceImpl(null);

        ObjectNode node = args("调用趋势", "<div>hi</div>");
        node.put("caption", "近 7 天调用量");
        Map<String, Object> meta = detail.generateMeta("render_page", node);

        assertNotNull(meta);
        assertEquals("render", meta.get("action"));
        assertEquals("调用趋势", meta.get("target"));
        assertTrue(String.valueOf(meta.get("summary")).contains("近 7 天调用量"));
        assertNotNull(meta.get("size"));
    }
}
