package com.example.platform.typedschema.guard;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;

/**
 * AST guard that detects untyped jOOQ DSL calls in Java source files.
 *
 * <p>Uses JavaParser to perform real AST analysis, correctly ignoring
 * comments and string literals. Detects:</p>
 * <ul>
 *   <li>{@code DSL.table(...)} — should use generated table constants</li>
 *   <li>{@code DSL.field(...)} — should use generated table field constants</li>
 *   <li>{@code DSL.name(...)} — should use generated table/field name constants</li>
 * </ul>
 *
 * <p>Handles edge cases:</p>
 * <ul>
 *   <li>Static imports: {@code import static org.jooq.impl.DSL.table}</li>
 *   <li>Multiline calls: AST parses across line boundaries</li>
 *   <li>String forwarding: passes through to argument analysis</li>
 *   <li>Generated table references: {@code Tables.SOME_TABLE} is allowed</li>
 * </ul>
 *
 * <p>Usage:</p>
 * <pre>{@code
 * List<UntypedCallViolation> violations = JooqUntypedCallGuard.scan(rootPath);
 * }</pre>
 */
public final class JooqUntypedCallGuard {

    /** Qualified DSL class name for static import detection. */
    private static final String DSL_QUALIFIED = "org.jooq.impl.DSL";

    /** Method names that are untyped when called on DSL. */
    private static final Set<String> UNTYPED_METHODS = Set.of("table", "field", "name");

    private JooqUntypedCallGuard() {
        // utility class
    }

    /**
     * Scan a directory tree for Java files containing untyped jOOQ DSL calls.
     *
     * @param root the root directory to scan
     * @return list of violations found
     * @throws IOException if a file cannot be read
     */
    public static List<UntypedCallViolation> scan(Path root) throws IOException {
        List<UntypedCallViolation> violations = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (file.toString().endsWith(".java")) {
                    violations.addAll(scanFile(file));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return violations;
    }

    /**
     * Scan a single Java file for untyped jOOQ DSL calls using AST analysis.
     *
     * @param file the Java source file to scan
     * @return list of violations found in this file
     * @throws IOException if the file cannot be read
     */
    public static List<UntypedCallViolation> scanFile(Path file) throws IOException {
        List<UntypedCallViolation> violations = new ArrayList<>();
        String filePath = file.toString();

        var parser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
        var parsed = parser.parse(file);
        if (!parsed.isSuccessful()) {
            throw new IOException("Cannot parse Java guard input " + file.getFileName());
        }
        var cu = parsed.getResult().orElseThrow();
        Set<String> imported = new HashSet<>();
        for (var declaration : cu.getImports()) {
            if (!declaration.isStatic()) continue;
            String name = declaration.getNameAsString();
            if (declaration.isAsterisk() && name.equals(DSL_QUALIFIED)) {
                imported.addAll(UNTYPED_METHODS);
            } else if (name.startsWith(DSL_QUALIFIED + ".")) {
                imported.add(name.substring(DSL_QUALIFIED.length() + 1));
            }
        }

        cu.accept(new VoidVisitorAdapter<Void>() {
            @Override
            public void visit(MethodCallExpr call, Void arg) {
                super.visit(call, arg);
                String method = call.getNameAsString();
                if (UNTYPED_METHODS.contains(method) && call.getScope()
                        .map(JooqUntypedCallGuard::isDsl).orElseGet(() -> imported.contains(method))) {
                    violations.add(new UntypedCallViolation(filePath, call.getBegin().orElseThrow().line,
                            "DSL." + method, call.toString()));
                }
            }

            @Override
            public void visit(MethodReferenceExpr ref, Void arg) {
                super.visit(ref, arg);
                if (UNTYPED_METHODS.contains(ref.getIdentifier()) && isDsl(ref.getScope())) {
                    violations.add(new UntypedCallViolation(filePath, ref.getBegin().orElseThrow().line,
                            "DSL::" + ref.getIdentifier(), ref.toString()));
                }
            }
        }, null);
        return violations;
    }

    private static boolean isDsl(Expression scope) {
        String name = scope.toString();
        return name.equals("DSL") || name.equals(DSL_QUALIFIED);
    }

    /**
     * A single untyped jOOQ DSL call violation.
     *
     * @param filePath   path to the file containing the violation
     * @param lineNumber line number (1-based) of the violation
     * @param callType   the type of untyped call (e.g., "DSL.table")
     * @param lineText   the source text containing the violation
     */
    public record UntypedCallViolation(
        String filePath,
        int lineNumber,
        String callType,
        String lineText
    ) {
        /**
         * Generate a stable site identifier for allowlist matching.
         * Format: filePath:lineNumber
         */
        public String stableSiteId() {
            return filePath + ":" + lineNumber;
        }
    }
}
