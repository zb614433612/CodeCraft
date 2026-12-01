package com.example.agentdeepseek.service.codeindex;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用 javac 的 Tree API 把 Java 源码解析成符号（只解析，不编译）。
 *
 * <p><b>为什么不用 JavaParser / ANTLR</b>：JDK 自带完整的 Java 语法解析器，
 * 通过 {@code ToolProvider.getSystemJavaCompiler()} 拿到 {@link JavaCompiler}，
 * 再转成 {@link JavacTask} 调 {@link JavacTask#parse()} 就能拿到
 * {@link CompilationUnitTree}（AST），零第三方依赖。实测比 ECJ 解析器还快。</p>
 *
 * <p><b>关键参数 {@code -proc:none}</b>：关掉注解处理器。
 * 否则编译期会去跑 Lombok / MapStruct 之类的 processor，既没必要又可能报错 ——
 * 我们只要语法树，不要求源码能通过注解处理。</p>
 */
@Slf4j
@Component
public class JavaSourceIndexer {

    /**
     * 单批解析的文件数。
     *
     * <p>AST 会一直留在内存里直到这批解析完，一次塞几千个文件容易把堆顶高；
     * 200 个一批在内存和批次数之间比较平衡。</p>
     */
    private static final int BATCH_SIZE = 200;

    /** 方法签名截断长度 */
    private static final int SIGNATURE_MAX = 160;

    /**
     * 批量解析 Java 文件。
     *
     * @param rootDir 项目根目录（用于把绝对路径转成相对路径）
     * @param files   待解析的 .java 文件
     * @return 相对路径 → 该文件的符号；解析失败的文件不会出现在结果里
     */
    public Map<String, CodeIndex.FileSymbols> parse(Path rootDir, List<Path> files) {
        Map<String, CodeIndex.FileSymbols> result = new LinkedHashMap<>();
        if (files == null || files.isEmpty()) {
            return result;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            // 极少数情况：跑在 JRE 而非 JDK 上（没有 javac）
            log.warn("当前运行环境没有 javac（可能用了 JRE），代码索引不可用");
            return result;
        }
        for (int i = 0; i < files.size(); i += BATCH_SIZE) {
            List<Path> batch = files.subList(i, Math.min(i + BATCH_SIZE, files.size()));
            parseBatch(compiler, rootDir, batch, result);
        }
        return result;
    }

    private void parseBatch(JavaCompiler compiler, Path rootDir, List<Path> batch,
                            Map<String, CodeIndex.FileSymbols> out) {
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager fileManager =
                compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8);
        try {
            JavacTask task = (JavacTask) compiler.getTask(null, fileManager, diagnostics,
                    List.of("-proc:none", "-nowarn"), null,
                    fileManager.getJavaFileObjectsFromPaths(batch));
            Trees trees = Trees.instance(task);
            SourcePositions positions = trees.getSourcePositions();
            for (CompilationUnitTree cu : task.parse()) {
                String rel = relativeOf(rootDir, cu.getSourceFile().toUri());
                if (rel == null) {
                    continue;
                }
                try {
                    out.put(rel, scan(cu, positions));
                } catch (RuntimeException e) {
                    // 单个文件结构异常（语法错误等）：跳过，不影响整批
                    log.debug("扫描失败 {}: {}", rel, e.getMessage());
                }
            }
        } catch (Exception e) {
            // parse 阶段对语法错误是宽容的（能给出部分树），这里兜的是更底层的问题
            log.debug("解析批次失败（跳过 {} 个文件）: {}", batch.size(), e.getMessage());
        } finally {
            try {
                fileManager.close();
            } catch (IOException ignored) {
                // 关不掉也没办法，下一批会新建
            }
        }
    }

    /** 遍历一个编译单元，抽出类型与方法声明 */
    private CodeIndex.FileSymbols scan(CompilationUnitTree cu, SourcePositions positions) {
        CodeIndex.FileSymbols symbols = new CodeIndex.FileSymbols();
        String pkg = cu.getPackageName() == null ? "" : cu.getPackageName().toString();
        symbols.setPackageName(pkg);
        LineMap lineMap = cu.getLineMap();

        new TreePathScanner<Void, Void>() {

            /** 当前所在的类型链（支持内部类：外层 → 内层） */
            private final Deque<String> ownerNames = new ArrayDeque<>();
            private final Deque<String> ownerFqns = new ArrayDeque<>();

            @Override
            public Void visitClass(ClassTree node, Void unused) {
                String simple = node.getSimpleName().toString();
                if (!simple.isEmpty()) {
                    String fqn = pkg.isEmpty() ? simple : pkg + "." + simple;
                    CodeIndex.TypeSymbol type = new CodeIndex.TypeSymbol();
                    type.setSimpleName(simple);
                    type.setFqn(fqn);
                    type.setKind(kindOf(node.getKind()));
                    type.setLine(lineOf(positions.getStartPosition(cu, node), lineMap));
                    type.setPackageName(pkg);
                    for (Tree itf : node.getImplementsClause()) {
                        type.getInterfaces().add(simpleNameOf(itf));
                    }
                    if (node.getExtendsClause() != null) {
                        type.setSuperClass(simpleNameOf(node.getExtendsClause()));
                    }
                    symbols.getTypes().add(type);
                }
                ownerNames.push(simple);
                ownerFqns.push(pkg.isEmpty() ? simple : pkg + "." + simple);
                try {
                    return super.visitClass(node, unused);
                } finally {
                    ownerNames.pop();
                    ownerFqns.pop();
                }
            }

            @Override
            public Void visitMethod(MethodTree node, Void unused) {
                String name = node.getName().toString();
                String owner = ownerNames.peek();
                // 构造器不参与「跳转方法」：名字和类名相同，跳过去就是类声明本身
                if (owner != null && !owner.isEmpty() && !name.equals(owner)) {
                    CodeIndex.MethodSymbol method = new CodeIndex.MethodSymbol();
                    method.setName(name);
                    method.setOwner(owner);
                    method.setOwnerFqn(ownerFqns.peek());
                    method.setLine(lineOf(positions.getStartPosition(cu, node), lineMap));
                    method.setAbstractMethod(node.getBody() == null);
                    method.setSignature(signatureOf(node));
                    symbols.getMethods().add(method);
                }
                return super.visitMethod(node, unused);
            }
        }.scan(cu, null);

        return symbols;
    }

    /** Tree.Kind → 便于前端展示的类型字符串 */
    private String kindOf(Tree.Kind kind) {
        return switch (kind) {
            case INTERFACE -> "interface";
            case ENUM -> "enum";
            case RECORD -> "record";
            case ANNOTATION_TYPE -> "annotation";
            default -> "class";
        };
    }

    /**
     * 从类型节点取出简单名。
     *
     * <p>{@code Tree.toString()} 是源码文本，可能带泛型（{@code List<Foo>}）
     * 或全限定名（{@code java.util.List}），这里统一裁成简单名。</p>
     */
    private String simpleNameOf(Tree tree) {
        if (tree == null) {
            return null;
        }
        String text = tree.toString();
        int generic = text.indexOf('<');
        if (generic > 0) {
            text = text.substring(0, generic);
        }
        int dot = text.lastIndexOf('.');
        return dot >= 0 ? text.substring(dot + 1) : text;
    }

    /** 拼一个简短可读的签名：`AgentConfig update(Long, AgentConfig)` */
    private String signatureOf(MethodTree node) {
        StringBuilder sb = new StringBuilder();
        if (node.getReturnType() != null) {
            sb.append(simpleNameOf(node.getReturnType())).append(' ');
        }
        sb.append(node.getName()).append('(');
        List<? extends VariableTree> params = node.getParameters();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Tree type = params.get(i).getType();
            sb.append(type == null ? "?" : simpleNameOf(type));
        }
        sb.append(')');
        String text = sb.toString();
        return text.length() > SIGNATURE_MAX ? text.substring(0, SIGNATURE_MAX) + "…" : text;
    }

    private int lineOf(long position, LineMap lineMap) {
        if (position < 0 || lineMap == null) {
            return 1;
        }
        return (int) lineMap.getLineNumber(position);
    }

    /** 绝对路径 → 相对项目根的路径（统一 / 分隔）；不在项目内返回 null */
    private String relativeOf(Path rootDir, URI uri) {
        try {
            Path path = Paths.get(uri);
            return rootDir.relativize(path).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return null;
        }
    }
}
