package com.example.agentdeepseek.workspace.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.workspace.model.dto.FileInspectDto;
import com.example.agentdeepseek.workspace.model.dto.FileStatDto;
import com.example.agentdeepseek.workspace.model.vo.DefinitionVO;
import com.example.agentdeepseek.workspace.model.vo.DirectoryEntry;
import com.example.agentdeepseek.workspace.model.vo.ProjectTreeNode;
import com.example.agentdeepseek.workspace.model.vo.TextMatchVO;
import com.example.agentdeepseek.workspace.service.ProjectService;
import com.example.agentdeepseek.workspace.service.CodeFormatService;
import com.example.agentdeepseek.workspace.service.CodeIndexService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 项目文件树控制器
 * 提供项目目录结构查询接口，用于编码助手的文件树面板
 */
@Slf4j
@RestController
@RequestMapping("/api/project")
@Tag(name = "项目文件树", description = "项目目录结构查询接口")
public class ProjectController {

    private final ProjectService projectService;
    private final CodeIndexService codeIndexService;
    private final CodeFormatService codeFormatService;

    public ProjectController(ProjectService projectService, CodeIndexService codeIndexService,
                             CodeFormatService codeFormatService) {
        this.projectService = projectService;
        this.codeIndexService = codeIndexService;
        this.codeFormatService = codeFormatService;
    }

    @GetMapping("/tree")
    @Operation(summary = "获取项目文件树", description = "返回项目目录结构树，支持指定根目录和递归深度")
    public ApiResponse<ProjectTreeNode> getProjectTree(
            @Parameter(description = "项目根目录路径，为空则使用当前项目目录")
            @RequestParam(defaultValue = "") String root,
            @Parameter(description = "递归深度，默认10")
            @RequestParam(defaultValue = "10") int depth) {
        log.debug("获取项目文件树，根目录: {}, 深度: {}", root.isEmpty() ? "当前项目" : root, depth);
        ProjectTreeNode tree = projectService.getProjectTree(root, depth);
        return ApiResponse.success(tree);
    }

    @GetMapping("/drives")
    @Operation(summary = "获取系统盘符/根目录列表", description = "Windows 返回 C:/, D:/ 等；Linux/Mac 返回 /")
    public ApiResponse<List<DirectoryEntry>> listDrives() {
        List<DirectoryEntry> drives = projectService.listDrives();
        return ApiResponse.success(drives);
    }

    @GetMapping("/children")
    @Operation(summary = "获取指定目录下的子目录列表", description = "返回指定路径下的子目录和文件列表，用于目录浏览器逐层导航和终端补全")
    public ApiResponse<List<DirectoryEntry>> listChildren(
            @Parameter(description = "父目录路径")
            @RequestParam String path,
            @Parameter(description = "是否包含文件，默认 false")
            @RequestParam(defaultValue = "false") boolean includeFiles) {
        List<DirectoryEntry> children = projectService.listChildren(path, includeFiles);
        return ApiResponse.success(children);
    }

    @GetMapping("/inspect")
    @Operation(summary = "检查文件能否按文本打开",
            description = "读取内容前先问一次：二进制文件（Office / PDF / 压缩包 / 可执行文件）与超大文件不应按文本读，"
                    + "否则只会得到乱码。返回是否存在 / 字节数 / 能否按文本打开 / 类别 / 提示文案")
    public ApiResponse<FileInspectDto> inspectFile(
            @Parameter(description = "文件路径（相对或绝对路径）")
            @RequestParam String path) {
        log.debug("检查文件: {}", path);
        return ApiResponse.success(projectService.inspectFile(path));
    }

    @GetMapping("/read")
    @Operation(summary = "读取文件内容", description = "读取指定文件的内容，返回文件文本。"
            + "二进制文件与超大文件会返回失败（body.message 说明原因），不会返回乱码文本")
    public ApiResponse<String> readFile(
            @Parameter(description = "文件路径（相对或绝对路径）")
            @RequestParam String path) {
        log.debug("读取文件: {}", path);
        String content = projectService.readFile(path);
        return ApiResponse.success(content);
    }

    @GetMapping("/resolve")
    @Operation(summary = "解析不完整文件路径", description = "将省略前缀的短路径（如 api/x.ts）在项目内按路径后缀匹配，返回候选文件的相对路径列表（精确匹配在前，最多50个）")
    public ApiResponse<List<String>> resolveFilePath(
            @Parameter(description = "项目根目录路径，为空则使用当前项目目录")
            @RequestParam(defaultValue = "") String root,
            @Parameter(description = "待解析的不完整路径（相对路径）")
            @RequestParam String path) {
        log.debug("解析文件路径: root={}, path={}", root.isEmpty() ? "当前项目" : root, path);
        return ApiResponse.success(projectService.resolveFilePath(root, path));
    }

    @GetMapping("/search")
    @Operation(summary = "按关键字搜索项目文件",
            description = "在项目内模糊搜索文件（忽略大小写）：文件名全等 > 文件名前缀 > 文件名包含 > 仅路径包含；"
                    + "自动跳过 .git / node_modules / target 等目录，返回相对路径列表（默认 100 条，最多 300 条）")
    public ApiResponse<List<String>> searchFiles(
            @Parameter(description = "项目根目录路径，为空则使用当前项目目录")
            @RequestParam(defaultValue = "") String root,
            @Parameter(description = "关键字（匹配文件名或相对路径）")
            @RequestParam String keyword,
            @Parameter(description = "返回条数上限，默认 100，最多 300")
            @RequestParam(defaultValue = "100") int limit) {
        return ApiResponse.success(projectService.searchFiles(root, keyword, limit));
    }

    @GetMapping("/search-text")
    @Operation(summary = "全项目文本搜索",
            description = "逐文件逐行匹配关键字（忽略大小写），返回命中行的路径 / 行号 / 列号 / 原文；"
                    + "跳过 .git / node_modules / target 等目录与二进制文件，单文件超过 2MB 跳过")
    public ApiResponse<List<TextMatchVO>> searchText(
            @Parameter(description = "项目根目录路径，为空则使用当前项目目录")
            @RequestParam(defaultValue = "") String root,
            @Parameter(description = "关键字（忽略大小写）")
            @RequestParam String keyword,
            @Parameter(description = "命中行数上限，默认 200，最多 500")
            @RequestParam(defaultValue = "200") int limit) {
        return ApiResponse.success(projectService.searchText(root, keyword, limit));
    }

    @GetMapping("/stat")
    @Operation(summary = "读取文件状态",
            description = "返回文件是否存在 / 字节数 / 最后修改时间（epoch millis），供编辑器轮询判断文件是否被外部改过")
    public ApiResponse<FileStatDto> statFile(
            @Parameter(description = "文件路径（绝对路径，或相对当前工作目录）")
            @RequestParam String path) {
        return ApiResponse.success(projectService.statFile(path));
    }

    @GetMapping("/definition")
    @Operation(summary = "代码符号定位（Ctrl + 左键跳转）",
            description = "基于项目级 javac 语法树索引返回定义位置：类型声明（class/interface/enum/record）、"
                    + "方法声明、接口的实现类。JDK / 第三方库符号不在项目内，返回空列表；"
                    + "结果按 score 降序（同文件 > 同目录 > 其他），前端取第一条直接跳转")
    public ApiResponse<List<DefinitionVO>> searchDefinition(
            @Parameter(description = "项目根目录路径，为空则使用当前项目目录")
            @RequestParam(defaultValue = "") String root,
            @Parameter(description = "当前文件绝对路径（用于 import 消歧与接收者类型推导，可为空）")
            @RequestParam(required = false) String file,
            @Parameter(description = "被点击的标识符（方法名 / 类名）")
            @RequestParam String symbol,
            @Parameter(description = "点击所在行号（1 起，0 表示未提供）")
            @RequestParam(defaultValue = "0") int line,
            @Parameter(description = "返回条数上限，默认 10，最多 50")
            @RequestParam(defaultValue = "10") int limit) {
        log.debug("符号定位: root={}, file={}, symbol={}, line={}",
                root.isEmpty() ? "当前项目" : root, file, symbol, line);
        return ApiResponse.success(projectService.searchDefinition(root, file, symbol, line, limit));
    }

    @GetMapping("/symbols")
    @Operation(summary = "项目内可跳转符号清单",
            description = "返回项目索引里的所有类型名与方法名，供编辑器按住 Ctrl 时决定给哪些词画下划线。"
                    + "不在清单里的符号（JDK / 第三方库类型）本来就没有项目内定义，画线只会误导")
    public ApiResponse<Map<String, List<String>>> projectSymbols(
            @Parameter(description = "项目根目录路径，为空则使用当前项目目录")
            @RequestParam(defaultValue = "") String root) {
        return ApiResponse.success(codeIndexService.symbols(root));
    }

    @PostMapping("/format")
    @Operation(summary = "格式化代码（当前只支持 Java）",
            description = "接收文件路径与内容，返回格式化后的内容。只做文本转换，不落盘 —— "
                    + "前端拿到结果替换编辑器内容，用户仍可撤销、对比后再保存。"
                    + "非 Java 文件返回 supported=false，由前端用 Prettier 处理")
    public ApiResponse<Map<String, Object>> formatCode(@RequestBody Map<String, String> body) {
        String path = body.get("path");
        String content = body.get("content");
        Map<String, Object> data = new HashMap<>();
        if (!codeFormatService.supports(path)) {
            data.put("supported", false);
            return ApiResponse.success(data);
        }
        data.put("supported", true);
        try {
            String formatted = codeFormatService.formatJava(content == null ? "" : content);
            data.put("content", formatted);
            data.put("changed", !formatted.equals(content));
        } catch (IllegalArgumentException e) {
            // 语法错误之类的「用户输入问题」，正常返回给前端提示，不算服务端错误
            data.put("error", e.getMessage());
        }
        return ApiResponse.success(data);
    }

    @GetMapping("/raw")
    @Operation(summary = "读取文件原始字节", description = "返回文件原始字节流（图片/PDF 等二进制预览用），Content-Type 按扩展名推断")
    public ResponseEntity<byte[]> rawFile(
            @Parameter(description = "文件路径（相对或绝对路径）")
            @RequestParam String path) {
        log.debug("读取文件原始字节: {}", path);
        byte[] bytes = projectService.readFileBytes(path);
        MediaType mediaType = parseMediaType(path);
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=60")
                .body(bytes);
    }

    /** 按文件扩展名推断 Content-Type（图片优先，其余按常见文档类型，未知回退 octet-stream） */
    private MediaType parseMediaType(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) return MediaType.IMAGE_PNG;
        if (lower.endsWith(".gif")) return MediaType.IMAGE_GIF;
        if (lower.endsWith(".webp")) return MediaType.parseMediaType("image/webp");
        if (lower.endsWith(".bmp")) return MediaType.parseMediaType("image/bmp");
        if (lower.endsWith(".svg")) return MediaType.parseMediaType("image/svg+xml");
        if (lower.endsWith(".ico")) return MediaType.parseMediaType("image/x-icon");
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return MediaType.IMAGE_JPEG;
        if (lower.endsWith(".pdf")) return MediaType.APPLICATION_PDF;
        // 生成视频（image/video 生成工具产物）预览用
        if (lower.endsWith(".mp4")) return MediaType.parseMediaType("video/mp4");
        if (lower.endsWith(".webm")) return MediaType.parseMediaType("video/webm");
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    @PostMapping("/write")
    @Operation(summary = "写入文件内容", description = "将内容写入指定文件")
    public ApiResponse<Void> writeFile(@RequestBody Map<String, String> body) {
        String path = body.get("path");
        String content = body.get("content");
        log.debug("写入文件: {}", path);
        projectService.writeFile(path, content);
        return ApiResponse.success(null);
    }

    // ==================== 类内异常处理（仅作用于本控制器，body.code 与项目惯例一致） ====================

    /**
     * 参数类错误（路径为空 / 文件不存在 / 二进制文件不能按文本读）。
     *
     * <p>此前这些异常没有兜底处理，前端拿到的是 Spring 默认错误页（没有 code / message），
     * 于是「为什么读不到这个文件」的原因全部丢失，只能看到一个笼统的 500。</p>
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<Void> handleBadRequest(IllegalArgumentException e) {
        log.warn("项目文件接口参数错误: {}", e.getMessage());
        return ApiResponse.error(400, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ApiResponse<Void> handleServiceError(IllegalStateException e) {
        log.error("项目文件接口服务错误: {}", e.getMessage());
        return ApiResponse.error(500, e.getMessage());
    }
}
