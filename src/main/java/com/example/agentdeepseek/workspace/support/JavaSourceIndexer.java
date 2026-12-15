package com.example.agentdeepseek.workspace.support;

import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.workspace.model.entity.CodeIndex;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把 Java 源码解析成符号（只解析，不编译）。
 *
 * <p><b>为什么不用 javac 的 Tree API</b>（这是 4.2.0 启动崩溃的根因）：
 * {@code com.sun.source.tree.*} 属于 JDK 的 <b>jdk.compiler 模块</b>，
 * 而桌面端打包时用 jlink 裁剪过 JRE，只保留了运行 Spring Boot 必需的模块 ——
 * 里面没有 jdk.compiler，于是应用一启动就 {@code NoClassDefFoundError: com/sun/source/tree/Tree}。
 * 那个类不是标准 API，补模块又会让每个安装包大十几 MB。</p>
 *
 * <p><b>改用 Eclipse JDT 的 ASTParser</b>：它是 Eclipse 自带的 Java 编译器前端（ECJ），
 * 纯 Java 实现、打成普通 jar，不依赖任何 JDK 内部模块，在裁剪 JRE 里照常工作。
 * 而且 {@code org.eclipse.jdt.core} 本来就已经为「一键格式化」引入，等于零新增体积。</p>
 *
 * <p><b>只解析不做绑定解析</b>（{@code setResolveBindings(false)}）：拆解符号不需要知道
 * 每个类型指向哪里，关掉绑定可以省掉整个依赖查找阶段，几百个文件也就几秒。</p>
 */
@Slf4j
@Component
public class JavaSourceIndexer {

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
        for (Path file : files) {
            try {
                String rel = relativeOf(rootDir, file);
                if (rel == null) {
                    continue;
                }
                CodeIndex.FileSymbols symbols = parseOne(file);
                if (symbols != null) {
                    result.put(rel, symbols);
                }
            } catch (Throwable e) {
                // 单个文件解析异常（语法错误、编码问题）：跳过，不影响整批
                log.debug("解析失败 {}: {}", file.getFileName(), e.toString());
            }
        }
        return result;
    }

    /** 解析单个文件；读不到源码或 AST 为空时返回 null */
    private CodeIndex.FileSymbols parseOne(Path file) {
        String source;
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            source = FileEncodingDetector.readString(file);
        } catch (Exception e) {
            return null;
        }
        if (source == null || source.isBlank()) {
            return null;
        }

        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(source.toCharArray());
        // 关掉绑定解析：不需要知道每个符号指向谁，省掉整个依赖查找阶段
        parser.setResolveBindings(false);
        parser.setBindingsRecovery(false);
        // 语句级容错：正在编辑的文件语法不完整时也尽量产出 AST（和 IDE 一样宽容）
        parser.setStatementsRecovery(true);

        CompilationUnit cu;
        try {
            cu = (CompilationUnit) parser.createAST(null);
        } catch (Throwable e) {
            return null;
        }
        if (cu == null) {
            return null;
        }

        CodeIndex.FileSymbols symbols = new CodeIndex.FileSymbols();
        // JDT 里取包声明的方法是 getPackage()（不是 getPackageDeclaration）
        PackageDeclaration pkgDecl = cu.getPackage();
        String pkgName = pkgDecl == null ? "" : pkgDecl.getName().getFullyQualifiedName();
        symbols.setPackageName(pkgName);

        cu.accept(new ASTVisitor() {

            /** 当前所在的类型链（支持内部类：外层 → 内层） */
            private final Deque<String> ownerNames = new ArrayDeque<>();
            private final Deque<String> ownerFqns = new ArrayDeque<>();

            @Override
            public boolean visit(TypeDeclaration node) {
                addType(node.getName().getIdentifier(),
                        node.isInterface() ? "interface" : "class",
                        cu.getLineNumber(node.getStartPosition()), pkgName);
                ownerNames.push(node.getName().getIdentifier());
                ownerFqns.push(fqnOf(pkgName, node.getName().getIdentifier()));
                // 接口的 superInterfaceTypes 就是 implements；类的则是 extends 接口
                for (Object itf : node.superInterfaceTypes()) {
                    lastType().getInterfaces().add(simpleNameOf((Type) itf));
                }
                if (node.getSuperclassType() != null) {
                    lastType().setSuperClass(simpleNameOf(node.getSuperclassType()));
                }
                return true;
            }

            @Override
            public void endVisit(TypeDeclaration node) {
                ownerNames.poll();
                ownerFqns.poll();
            }

            @Override
            public boolean visit(EnumDeclaration node) {
                addType(node.getName().getIdentifier(), "enum",
                        cu.getLineNumber(node.getStartPosition()), pkgName);
                for (Object itf : node.superInterfaceTypes()) {
                    lastType().getInterfaces().add(simpleNameOf((Type) itf));
                }
                ownerNames.push(node.getName().getIdentifier());
                ownerFqns.push(fqnOf(pkgName, node.getName().getIdentifier()));
                return true;
            }

            @Override
            public void endVisit(EnumDeclaration node) {
                ownerNames.poll();
                ownerFqns.poll();
            }

            @Override
            public boolean visit(AnnotationTypeDeclaration node) {
                addType(node.getName().getIdentifier(), "annotation",
                        cu.getLineNumber(node.getStartPosition()), pkgName);
                return true;
            }

            @Override
            public boolean visit(RecordDeclaration node) {
                addType(node.getName().getIdentifier(), "record",
                        cu.getLineNumber(node.getStartPosition()), pkgName);
                for (Object itf : node.superInterfaceTypes()) {
                    lastType().getInterfaces().add(simpleNameOf((Type) itf));
                }
                ownerNames.push(node.getName().getIdentifier());
                ownerFqns.push(fqnOf(pkgName, node.getName().getIdentifier()));
                return true;
            }

            @Override
            public void endVisit(RecordDeclaration node) {
                ownerNames.poll();
                ownerFqns.poll();
            }

            @Override
            public boolean visit(MethodDeclaration node) {
                String name = node.getName().getIdentifier();
                String owner = ownerNames.peek();
                // 构造器不参与「跳转方法」：名字和类名相同，跳过去就是类声明本身
                if (owner != null && !owner.isEmpty() && !name.equals(owner)) {
                    CodeIndex.MethodSymbol method = new CodeIndex.MethodSymbol();
                    method.setName(name);
                    method.setOwner(owner);
                    method.setOwnerFqn(ownerFqns.peek());
                    method.setLine(cu.getLineNumber(node.getStartPosition()));
                    method.setAbstractMethod(node.getBody() == null);
                    method.setSignature(signatureOf(node));
                    symbols.getMethods().add(method);
                }
                return true;
            }

            private void addType(String simpleName, String kind, int line, String pkg) {
                if (simpleName == null || simpleName.isEmpty()) {
                    return;
                }
                CodeIndex.TypeSymbol type = new CodeIndex.TypeSymbol();
                type.setSimpleName(simpleName);
                type.setFqn(fqnOf(pkg, simpleName));
                type.setKind(kind);
                type.setLine(line);
                type.setPackageName(pkg);
                symbols.getTypes().add(type);
            }

            /** 刚加入的类型（用于回填 implements / extends） */
            private CodeIndex.TypeSymbol lastType() {
                return symbols.getTypes().get(symbols.getTypes().size() - 1);
            }
        });

        return symbols;
    }

    private String fqnOf(String pkg, String simpleName) {
        return pkg == null || pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
    }

    /**
     * 从类型节点取出简单名。
     *
     * <p>{@code Type.toString()} 是源码文本，可能带泛型（{@code List<Foo>}）
     * 或全限定名（{@code java.util.List}），这里统一裁成简单名。</p>
     */
    private String simpleNameOf(Type type) {
        if (type == null) {
            return null;
        }
        String text = type.toString();
        int generic = text.indexOf('<');
        if (generic > 0) {
            text = text.substring(0, generic);
        }
        int dot = text.lastIndexOf('.');
        return dot >= 0 ? text.substring(dot + 1) : text;
    }

    /** 拼一个简短可读的签名：`AgentConfig update(Long, AgentConfig)` */
    private String signatureOf(MethodDeclaration node) {
        StringBuilder sb = new StringBuilder();
        if (node.getReturnType2() != null) {
            sb.append(simpleNameOf(node.getReturnType2())).append(' ');
        }
        sb.append(node.getName()).append('(');
        List<?> params = node.parameters();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Object p = params.get(i);
            sb.append(p instanceof SingleVariableDeclaration svd
                    ? simpleNameOf(svd.getType())
                    : "?");
        }
        sb.append(')');
        String text = sb.toString();
        return text.length() > SIGNATURE_MAX ? text.substring(0, SIGNATURE_MAX) + "…" : text;
    }

    /** 绝对路径 → 相对项目根的路径（统一 / 分隔）；不在项目内返回 null */
    private String relativeOf(Path rootDir, Path file) {
        try {
            Path abs = file.toAbsolutePath().normalize();
            Path root = rootDir.toAbsolutePath().normalize();
            if (!abs.startsWith(root)) {
                return null;
            }
            return root.relativize(abs).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return null;
        }
    }
}
