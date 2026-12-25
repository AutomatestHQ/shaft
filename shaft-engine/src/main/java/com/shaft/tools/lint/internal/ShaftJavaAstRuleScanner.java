package com.shaft.tools.lint.internal;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Internal {@link TreePathScanner} backing {@code ShaftJavaAstSecurityAndFlakeLinter}.
 * Kept strictly free of imports from {@code com.shaft.tools.lint} to avoid package import cycles.
 */
public final class ShaftJavaAstRuleScanner extends TreePathScanner<Void, Void> {
    private static final Set<String> RAW_DRIVER_TYPES = Set.of(
            "ChromeDriver", "FirefoxDriver", "EdgeDriver", "SafariDriver", "RemoteWebDriver", "InternetExplorerDriver");
    private static final Set<String> SQL_EXEC_METHODS = Set.of(
            "execute", "executeQuery", "executeUpdate", "executeLargeUpdate");

    /** Internal finding tuple decoupled from public API package. */
    public record RawFinding(String ruleId, String severity, String file, long line, String message) {
    }

    private final CompilationUnitTree cu;
    private final String fileName;
    private final SourcePositions positions;
    private final List<RawFinding> findings = new ArrayList<>();
    private boolean inTestOrBeforeMethod;
    private Set<String> taintedVars = new HashSet<>();

    /**
     * Creates a scanner bound to one parsed compilation unit.
     *
     * @param cu        parsed compilation unit
     * @param fileName  logical file name
     * @param positions source positions lookup
     */
    public ShaftJavaAstRuleScanner(CompilationUnitTree cu, String fileName, SourcePositions positions) {
        this.cu = cu;
        this.fileName = fileName;
        this.positions = positions;
    }

    /** Returns an immutable snapshot of collected lint findings. */
    public List<RawFinding> findings() {
        return List.copyOf(findings);
    }

    @Override
    public Void visitClass(ClassTree node, Void unused) {
        Set<String> prevTaint = taintedVars;
        taintedVars = new HashSet<>(prevTaint);
        for (Tree member : node.getMembers()) {
            if (member instanceof VariableTree field
                    && field.getInitializer() != null
                    && isTaintedExpression(field.getInitializer(), taintedVars)) {
                taintedVars.add(field.getName().toString());
            }
        }
        try {
            return super.visitClass(node, null);
        } finally {
            taintedVars = prevTaint;
        }
    }

    @Override
    public Void visitMethod(MethodTree node, Void unused) {
        boolean prevFlag = inTestOrBeforeMethod;
        Set<String> prevTaint = taintedVars;
        inTestOrBeforeMethod = hasTestOrBeforeAnnotation(node);
        Set<String> methodTaint = new HashSet<>(prevTaint);
        for (VariableTree param : node.getParameters()) {
            methodTaint.add(param.getName().toString());
        }
        taintedVars = methodTaint;
        try {
            return super.visitMethod(node, null);
        } finally {
            inTestOrBeforeMethod = prevFlag;
            taintedVars = prevTaint;
        }
    }

    @Override
    public Void visitVariable(VariableTree node, Void unused) {
        checkStaticWebDriverField(node);
        String name = node.getName().toString();
        if (node.getInitializer() != null) {
            if (isTaintedExpression(node.getInitializer(), taintedVars)) {
                taintedVars.add(name);
            } else {
                taintedVars.remove(name);
            }
        }
        return super.visitVariable(node, null);
    }

    @Override
    public Void visitAssignment(AssignmentTree node, Void unused) {
        String target = normalizeExpr(node.getVariable());
        if (!target.isEmpty()) {
            String varName = simpleTypeName(target);
            if (isTaintedExpression(node.getExpression(), taintedVars)) {
                taintedVars.add(varName);
            } else {
                taintedVars.remove(varName);
            }
        }
        return super.visitAssignment(node, null);
    }

    @Override
    public Void visitNewClass(NewClassTree node, Void unused) {
        String typeName = simpleTypeName(node.getIdentifier().toString());
        if (RAW_DRIVER_TYPES.contains(typeName)) {
            add("SHAFT-DRIVER-001", "ERROR", node,
                    "Leaked raw `" + typeName + "` bypasses SHAFT.GUI.WebDriver lifecycle.");
        }
        if ("ProcessBuilder".equals(typeName) && anyArgTainted(node.getArguments())) {
            add("SHAFT-SEC-001", "ERROR", node,
                    "Tainted input flows into ProcessBuilder command.");
        }
        return super.visitNewClass(node, null);
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
        checkThreadSleep(node);
        checkSelfEquals(node);
        checkTaintedExecOrSql(node);
        return super.visitMethodInvocation(node, null);
    }

    @Override
    public Void visitBinary(BinaryTree node, Void unused) {
        if (node.getKind() == Tree.Kind.EQUAL_TO || node.getKind() == Tree.Kind.NOT_EQUAL_TO) {
            String left = normalizeExpr(node.getLeftOperand());
            String right = normalizeExpr(node.getRightOperand());
            if (!left.isEmpty() && left.equals(right)) {
                add("SHAFT-ASSERT-001", "WARNING", node,
                        "Self-comparison tautology `" + left + " == " + right + "`.");
            }
        }
        return super.visitBinary(node, null);
    }

    private void checkStaticWebDriverField(VariableTree node) {
        if (node.getModifiers() == null || !node.getModifiers().getFlags().contains(Modifier.STATIC)) {
            return;
        }
        String typeText = node.getType() == null ? "" : node.getType().toString();
        if (typeText.contains("WebDriver") && !typeText.contains("ThreadLocal")) {
            add("SHAFT-DRIVER-002", "ERROR", node,
                    "Static non-ThreadLocal WebDriver field breaks parallel test shards.");
        }
    }

    private void checkThreadSleep(MethodInvocationTree node) {
        if (!inTestOrBeforeMethod) {
            return;
        }
        if (node.getMethodSelect() instanceof MemberSelectTree ms
                && "sleep".equals(ms.getIdentifier().toString())
                && "Thread".equals(simpleTypeName(ms.getExpression().toString()))) {
            add("SHAFT-FLAKE-001", "WARNING", node,
                    "Avoid Thread.sleep(...) in @Test/@Before* methods; use SHAFT explicit waits.");
        }
    }

    private void checkSelfEquals(MethodInvocationTree node) {
        if (node.getMethodSelect() instanceof MemberSelectTree ms
                && "equals".equals(ms.getIdentifier().toString())
                && node.getArguments().size() == 1) {
            String recv = normalizeExpr(ms.getExpression());
            String arg = normalizeExpr(node.getArguments().getFirst());
            if (!recv.isEmpty() && recv.equals(arg)) {
                add("SHAFT-ASSERT-001", "WARNING", node,
                        "Self-assertion tautology `" + recv + ".equals(" + arg + ")`.");
            }
        }
    }

    private void checkTaintedExecOrSql(MethodInvocationTree node) {
        if (!(node.getMethodSelect() instanceof MemberSelectTree ms)) {
            return;
        }
        String methodName = ms.getIdentifier().toString();
        String receiver = ms.getExpression().toString();
        if ("exec".equals(methodName) && receiver.contains("Runtime") && anyArgTainted(node.getArguments())) {
            add("SHAFT-SEC-001", "ERROR", node,
                    "Tainted input flows into Runtime.getRuntime().exec(...).");
        } else if ("command".equals(methodName) && anyArgTainted(node.getArguments())) {
            add("SHAFT-SEC-001", "ERROR", node,
                    "Tainted input flows into ProcessBuilder.command(...).");
        } else if (SQL_EXEC_METHODS.contains(methodName) && anyArgTainted(node.getArguments())) {
            add("SHAFT-SEC-001", "ERROR", node,
                    "Tainted input flows into raw SQL `" + methodName + "(...)`; use PreparedStatement.");
        }
    }

    private boolean anyArgTainted(List<? extends ExpressionTree> args) {
        for (ExpressionTree arg : args) {
            if (isTaintedExpression(arg, taintedVars)) {
                return true;
            }
        }
        return false;
    }

    private boolean isTaintedExpression(ExpressionTree expr, Set<String> tainted) {
        String text = expr.toString();
        if (text.contains("System.getenv") || text.contains("System.getProperty")) {
            return true;
        }
        for (String varName : tainted) {
            if (containsIdentifier(text, varName)) {
                return true;
            }
        }
        return false;
    }

    private void add(String ruleId, String severity, Tree node, String message) {
        long pos = positions.getStartPosition(cu, node);
        LineMap lineMap = cu.getLineMap();
        long line = (pos >= 0 && lineMap != null) ? lineMap.getLineNumber(pos) : 1L;
        findings.add(new RawFinding(ruleId, severity, fileName, line, message));
    }

    private static boolean hasTestOrBeforeAnnotation(MethodTree method) {
        if (method.getModifiers() == null) {
            return false;
        }
        for (AnnotationTree ann : method.getModifiers().getAnnotations()) {
            String simple = simpleTypeName(ann.getAnnotationType().toString());
            if ("Test".equals(simple) || simple.startsWith("Before")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsIdentifier(String text, String identifier) {
        int idx = text.indexOf(identifier);
        while (idx >= 0) {
            boolean leftBoundary = idx == 0 || !Character.isJavaIdentifierPart(text.charAt(idx - 1));
            int end = idx + identifier.length();
            boolean rightBoundary = end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            idx = text.indexOf(identifier, idx + 1);
        }
        return false;
    }

    private static String normalizeExpr(ExpressionTree tree) {
        return tree == null ? "" : tree.toString().replaceAll("\\s+", "");
    }

    private static String simpleTypeName(String raw) {
        int dot = raw.lastIndexOf('.');
        return dot >= 0 ? raw.substring(dot + 1) : raw;
    }
}
