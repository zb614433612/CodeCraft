package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.model.vo.DefinitionVO;
import com.example.agentdeepseek.workspace.model.entity.CodeIndex;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 代码索引（workspace 域）。
 *
 * <p>用 javac 语法树建倒排索引，支撑「跳到定义」与「符号搜索」。索引按项目根路径懒加载并缓存，
 * 文件变更后由调用方 {@link #invalidate} 让它失效。</p>
 *
 * <p>批次 9b 起为接口，实现见 {@code impl/CodeIndexServiceImpl}。</p>
 */
public interface CodeIndexService {

    /**
     * 定位符号定义。
     *
     * @param rootPath    项目根目录
     * @param currentFile 当前文件绝对路径（可为空）
     * @param symbol      被点击的标识符
     * @param clickLine   点击所在行号（1 起；0 表示未知）
     * @param limit       返回条数上限
     * @return 按 score 降序的候选；JDK / 三方库符号返回空列表
     */
    List<DefinitionVO> search(String rootPath, String currentFile, String symbol,
                              int clickLine, int limit);

    /**
     * 项目内的符号总表（全量符号名 → 所属文件列表）。
     *
     * @param rootPath 项目根目录
     * @return 符号名 → 文件路径列表；索引不可用时返回空 Map
     */
    Map<String, List<String>> symbols(String rootPath);

    /**
     * 取（必要时构建）指定根目录的索引。
     *
     * @param rootDir 项目根目录
     * @return 索引对象；目录不存在时返回空索引
     */
    CodeIndex indexOf(Path rootDir);

    /**
     * 让某个根目录的索引失效，下次访问时重建。
     *
     * @param rootPath 项目根目录
     */
    void invalidate(String rootPath);

    /** 应用启动后预热当前项目索引（异步执行，不阻塞启动） */
    void warmUp();
}