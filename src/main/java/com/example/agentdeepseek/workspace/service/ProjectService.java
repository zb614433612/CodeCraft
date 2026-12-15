package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.model.dto.FileInspectDto;
import com.example.agentdeepseek.workspace.model.dto.FileStatDto;
import com.example.agentdeepseek.workspace.model.vo.DefinitionVO;
import com.example.agentdeepseek.workspace.model.vo.DirectoryEntry;
import com.example.agentdeepseek.workspace.model.vo.ProjectTreeNode;
import com.example.agentdeepseek.workspace.model.vo.TextMatchVO;

import java.util.List;

/**
 * 项目文件树服务接口
 */
public interface ProjectService {

    /**
     * 获取项目文件树
     * @param rootPath 项目根目录路径，为空则使用当前项目目录
     * @param depth 递归深度，默认4
     * @return 根节点
     */
    ProjectTreeNode getProjectTree(String rootPath, int depth);

    /**
     * 获取系统所有盘符/根目录
     * Windows 下返回 C:/, D:/, 等；Linux/Mac 返回 /
     */
    List<DirectoryEntry> listDrives();

    /**
     * 获取指定目录下的子目录（和文件）列表
     * @param parentPath 父目录路径
     * @param includeFiles 是否包含文件，默认 false
     */
    List<DirectoryEntry> listChildren(String parentPath, boolean includeFiles);

    /**
     * 检查文件能否按文本打开（编辑器 / 预览的二进制守卫）。
     *
     * <p>调用方在读内容<b>之前</b>先问一次：二进制文件（Office / PDF / 压缩包 / 可执行文件）
     * 和超大文件不该按文本读——按文本读出来只有乱码，还白占内存与传输体积。</p>
     *
     * @param filePath 文件路径（相对于项目根目录或绝对路径）
     * @return 判定结果（存在性 / 体积 / 能否按文本打开 / 类别 / 提示文案）
     */
    FileInspectDto inspectFile(String filePath);

    /**
     * 读取文件内容
     * @param filePath 文件路径（相对于项目根目录或绝对路径）
     * @return 文件内容
     */
    String readFile(String filePath);

    /**
     * 读取文件原始字节（用于图片等二进制文件的预览）
     * @param filePath 文件路径（相对于项目根目录或绝对路径）
     * @return 文件字节内容
     */
    byte[] readFileBytes(String filePath);

    /**
     * 写入文件内容
     * @param filePath 文件路径（相对于项目根目录或绝对路径）
     * @param content 文件内容
     */
    void writeFile(String filePath, String content);

    /**
     * 将"不完整路径"（如 LLM 输出时省略前缀的短路径 api/appearance.ts）解析为项目内真实文件的相对路径候选。
     * 匹配规则：文件相对路径与 partialPath 全等，或以 "/partialPath" 结尾；自动跳过 .git、node_modules、target 等排除目录。
     *
     * @param rootPath    项目根目录（绝对路径；为空时回退 ProjectRootContext / user.dir）
     * @param partialPath 待解析的不完整路径（相对路径形式）
     * @return 候选文件的相对路径列表（/ 分隔；精确匹配在前，最多 50 个）
     */
    List<String> resolveFilePath(String rootPath, String partialPath);

    /**
     * 在项目内按关键字搜索文件（文件树面板的搜索框、聊天里路径解析失败时的兜底）。
     *
     * <p>匹配口径（忽略大小写，命中任一即可）：
     * <ul>
     *   <li>文件名包含关键字（如 {@code App} → {@code src/App.vue}）</li>
     *   <li>相对路径包含关键字（如 {@code utils/mark} → {@code src/utils/markdown.ts}）</li>
     * </ul>
     * 排序优先级：文件名全等 &gt; 文件名前缀 &gt; 文件名包含 &gt; 仅路径包含；同级按路径长度升序（浅层优先）。</p>
     *
     * <p>与 {@link #resolveFilePath} 的差异：后者要求「整段路径」是真实路径的后缀，用于确认唯一目标；
     * 本方法只做「模糊查找」，返回多个候选交给用户挑。两者共用同一套目录排除规则
     * （跳过 .git / node_modules / target 等），遍历量达到上限即停止，避免超大仓库拖慢接口。</p>
     *
     * @param rootPath 项目根目录（绝对路径；为空时回退 ProjectRootContext / user.dir）
     * @param keyword  关键字（空串返回空列表；超过 200 字符按前 200 字符处理）
     * @param limit    返回条数上限（有效区间 1~300，超出按边界收敛）
     * @return 匹配文件的相对路径列表（/ 分隔）
     */
    List<String> searchFiles(String rootPath, String keyword, int limit);

    /**
     * 全项目文本搜索（全局搜索面板用）。
     *
     * <p>逐文件逐行匹配，忽略大小写；跳过构建产物 / 依赖 / IDE 目录，
     * 单文件超过 2MB 或二进制扩展名直接跳过 —— 不设这两道门，
     * 一个带 jar 包的仓库搜一次要几十秒。</p>
     *
     * @param rootPath 项目根目录（空串回退当前工作目录）
     * @param keyword  关键字（空串直接返回空列表）
     * @param limit    命中行数上限（1~500，默认 200）
     * @return 命中行列表（文件遍历顺序）
     */
    List<TextMatchVO> searchText(String rootPath, String keyword, int limit);

    /**
     * 读取文件的磁盘状态（是否存在 / 大小 / 最后修改时间）。
     *
     * <p>供编辑器轮询判断「文件被外部改过了」——只做一次 stat，不读内容。</p>
     *
     * @param filePath 文件路径（绝对路径，或相对当前工作目录）
     * @return 状态快照；不存在时 exists=false
     */
    FileStatDto statFile(String filePath);

    /**
     * 代码符号定位（编辑器里 Ctrl / ⌘ + 左键点符号时调用）。
     *
     * <p>实现基于项目级语法树索引（{@code CodeIndexService}）：首次构建后，
     * 每次跳转只是查内存倒排表，不遍历目录、不读源码。</p>
     *
     * @param rootPath    项目根目录（空则回退当前工作目录）
     * @param currentFile 当前文件绝对路径（用于 import 消歧与接收者推导，可为空）
     * @param symbol      被点击的标识符（仅字母/数字/下划线/美元符，最长 128）
     * @param line        点击所在行号（1 起；0 表示未知）——
     *                    用于从 {@code receiver.method(} 反推接收者类型
     * @param limit       返回条数上限（1~50）
     * @return 候选定义位置，按 score 降序；JDK / 三方库符号返回空列表
     */
    List<DefinitionVO> searchDefinition(String rootPath, String currentFile, String symbol,
                                        int line, int limit);
}
