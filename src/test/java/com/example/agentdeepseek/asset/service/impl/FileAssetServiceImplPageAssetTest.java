package com.example.agentdeepseek.asset.service.impl;

import com.example.agentdeepseek.asset.mapper.FileAssetMapper;
import com.example.agentdeepseek.asset.mapper.FileReferenceMapper;
import com.example.agentdeepseek.asset.model.entity.FileAsset;
import com.example.agentdeepseek.asset.model.vo.FileAssetVO;
import com.example.agentdeepseek.asset.support.FileAssetStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 页面注入新增的两个资产入口：saveLocalBytes（文本类本地资产）与 clearAssetReference（删轮次清引用）。
 *
 * <p>用真实的 FileAssetStore（临时目录）+ 代理 mapper：能验证到「本地副本真落盘」与
 * 「记录字段正确」；不依赖数据库与远端。</p>
 */
class FileAssetServiceImplPageAssetTest {

    @TempDir
    Path tempDir;

    private final List<FileAsset> inserted = new ArrayList<>();
    private final List<String> deletedRefs = new ArrayList<>();
    private final AtomicLong idSeq = new AtomicLong(1);

    private FileAssetServiceImpl newService() {
        FileAssetStore store = new FileAssetStore(tempDir.toString());

        FileAssetMapper assetMapper = (FileAssetMapper) Proxy.newProxyInstance(
                FileAssetMapper.class.getClassLoader(),
                new Class<?>[]{FileAssetMapper.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "insert": {
                            FileAsset asset = (FileAsset) args[0];
                            asset.setId(idSeq.getAndIncrement());
                            inserted.add(asset);
                            return 1;
                        }
                        case "toString":
                            return "StubFileAssetMapper";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException("本用例未模拟该方法: " + method.getName());
                    }
                });

        FileReferenceMapper refMapper = (FileReferenceMapper) Proxy.newProxyInstance(
                FileReferenceMapper.class.getClassLoader(),
                new Class<?>[]{FileReferenceMapper.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "deleteByAssetAndConversation":
                            deletedRefs.add(args[0] + ":" + args[1]);
                            return 1;
                        case "toString":
                            return "StubFileReferenceMapper";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException("本用例未模拟该方法: " + method.getName());
                    }
                });

        return new FileAssetServiceImpl(assetMapper, refMapper, null, store, null);
    }

    @Test
    @DisplayName("saveLocalBytes：写本地文件 + 登记 local / text/html / 自定义 source")
    void saveLocalBytesWritesLocalHtmlAsset() throws Exception {
        FileAssetServiceImpl service = newService();
        byte[] bytes = "<div>hi</div>".getBytes(StandardCharsets.UTF_8);

        FileAssetVO vo = service.saveLocalBytes(bytes, "测试页面.html", 42L, "text/html", "render_page");

        assertNotNull(vo.getId());
        assertEquals("text/html", vo.getMimeType());
        assertEquals("local", vo.getStorageType());
        assertEquals("render_page", vo.getSource());
        assertEquals(bytes.length, vo.getSize().intValue());
        assertEquals("测试页面.html", vo.getFilename());
        assertNull(vo.getFileId(), "本地资产没有远端 fileId");

        assertEquals(1, inserted.size(), "必须登记一条 file_asset 记录");
        FileAsset asset = inserted.get(0);
        assertEquals(42L, asset.getUserId().longValue());
        assertEquals("active", asset.getStatus());
        assertTrue(asset.getLocalPath().endsWith(".html"), "本地副本扩展名应跟随文件名");

        Path saved = tempDir.resolve(asset.getLocalPath());
        assertTrue(Files.exists(saved), "本地副本必须真落盘");
        assertEquals("<div>hi</div>", Files.readString(saved));
    }

    @Test
    @DisplayName("saveLocalBytes：空内容被拒，不产生记录")
    void saveLocalBytesRejectsEmpty() {
        FileAssetServiceImpl service = newService();

        assertThrows(IllegalArgumentException.class,
                () -> service.saveLocalBytes(new byte[0], "a.html", 42L, "text/html", "render_page"));
        assertTrue(inserted.isEmpty());
    }

    @Test
    @DisplayName("clearAssetReference：按资产 + 会话删除引用；空参数直接返回 0")
    void clearAssetReferenceDelegatesToMapper() {
        FileAssetServiceImpl service = newService();

        assertEquals(1, service.clearAssetReference(900L, 7L));
        assertEquals(List.of("900:7"), deletedRefs, "必须把资产 id 与会话 id 原样传给 mapper");

        assertEquals(0, service.clearAssetReference(null, 7L));
        assertEquals(0, service.clearAssetReference(900L, null));
        assertEquals(1, deletedRefs.size(), "空参数不应触碰 mapper");
    }
}
