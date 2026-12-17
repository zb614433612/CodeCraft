package com.example.agentdeepseek.asset.support;

import com.example.agentdeepseek.asset.mapper.FileAssetMapper;
import com.example.agentdeepseek.asset.model.entity.FileAsset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FileVisionService.buildFileBlocks 回归（2026-12-17 前缀断裂修复）。
 *
 * <p>背景：缓存里的块对象被多方共享，而 Bailian / MiMo / MiniMax 适配器在请求出口会
 * 就地 {@code stripImageDetail(messages)}（去掉 image_url.detail）。旧实现直接把缓存实例
 * 交出去 → 一次剔除后缓存永久缺 detail → 下一轮重建出的消息短 13 个字符 → 前缀断裂。
 * 本测试锁定「每次返回独立副本」这条不变式。</p>
 */
class FileVisionServiceBlockCopyTest {

    private FileAssetMapper mapper;
    private FileAssetStore store;
    private FilesApiClientManager filesApi;
    private FileVisionService service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        mapper = mock(FileAssetMapper.class);
        store = mock(FileAssetStore.class);
        filesApi = mock(FilesApiClientManager.class);
        service = new FileVisionService(mapper, store, filesApi);
    }

    @Test
    @DisplayName("buildFileBlocks：每次返回独立副本 —— 调用方就地 strip detail 不得污染缓存")
    void returnsIndependentCopiesSoInPlaceStripCannotPoisonCache() throws Exception {
        Path img = tempDir.resolve("shot.png");
        Files.write(img, new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4});

        FileAsset asset = new FileAsset();
        asset.setId(1L);
        asset.setUserId(7L);
        asset.setStatus("active");
        asset.setMimeType("image/png");
        asset.setSize(8L);
        asset.setLocalPath("shot.png");
        asset.setFilename("shot.png");

        when(mapper.selectById(1L)).thenReturn(asset);
        when(store.resolve("shot.png")).thenReturn(img);
        when(filesApi.supportsFilesApi("ali")).thenReturn(false);

        Map<String, Object> first = service.buildFileBlocks(List.of(1L), 7L, "ali").blocks().get(0);
        @SuppressWarnings("unchecked")
        Map<String, Object> firstInner = (Map<String, Object>) first.get("image_url");
        assertTrue(firstInner.containsKey("detail"), "首次构建的 image_url 块应带 detail");

        // 模拟 BailianClient.stripImageDetail 的就地改写
        firstInner.remove("detail");

        Map<String, Object> second = service.buildFileBlocks(List.of(1L), 7L, "ali").blocks().get(0);
        @SuppressWarnings("unchecked")
        Map<String, Object> secondInner = (Map<String, Object>) second.get("image_url");
        assertNotSame(first, second, "两次调用不得共享同一个块实例（否则缓存会被就地改写污染）");
        assertNotSame(firstInner, secondInner, "image_url 内层 map 也不得共享");
        assertTrue(secondInner.containsKey("detail"), "缓存里的块不能被调用方改写污染（detail 必须还在）");
    }

    @Test
    @DisplayName("buildFileBlocks：两次调用得到相同内容（副本不影响序列化结果）")
    void copiesKeepSameContent() throws Exception {
        Path img = tempDir.resolve("shot2.png");
        Files.write(img, new byte[]{(byte) 0x89, 'P', 'N', 'G', 9, 8, 7});

        FileAsset asset = new FileAsset();
        asset.setId(2L);
        asset.setUserId(7L);
        asset.setStatus("active");
        asset.setMimeType("image/png");
        asset.setSize(7L);
        asset.setLocalPath("shot2.png");
        asset.setFilename("shot2.png");

        when(mapper.selectById(2L)).thenReturn(asset);
        when(store.resolve("shot2.png")).thenReturn(img);
        when(filesApi.supportsFilesApi("ali")).thenReturn(false);

        Map<String, Object> a = service.buildFileBlocks(List.of(2L), 7L, "ali").blocks().get(0);
        Map<String, Object> b = service.buildFileBlocks(List.of(2L), 7L, "ali").blocks().get(0);

        org.junit.jupiter.api.Assertions.assertEquals(a, b, "两次构建的块内容应完全一致");
    }
}
