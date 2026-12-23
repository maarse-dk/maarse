// Lists the pieces and calls of Kotlin files with the Kotlin compiler's parser.
// Run as a single source file: java -cp kotlin-compiler.jar KotlinPieces.java
// stdin: the root folder, then one repo-relative path per line. stdout: JSON.

import com.intellij.openapi.util.Disposer;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiErrorElement;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles;
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.psi.*;

public class KotlinPieces {
    static final Pattern TEST_PATH = Pattern.compile("(^|/)(test|androidTest)/|Test\\.kts?$");

    static final class Piece {
        String kind, name, qualname, entry;
        int start, sig, end;
        boolean test;
        final List<String> calls = new ArrayList<>();
    }

    /** One file being walked. */
    static final class Walk {
        final List<Piece> pieces = new ArrayList<>();
        final int[] lineStarts;
        final boolean testFile;

        Walk(String text, boolean testFile) {
            this.testFile = testFile;
            int[] starts = new int[(int) text.chars().filter(c -> c == '\n').count() + 1];
            int n = 1;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') starts[n++] = i + 1;
            }
            lineStarts = starts;
        }

        int line(int offset) {
            int at = Arrays.binarySearch(lineStarts, offset);
            return at >= 0 ? at + 1 : -at - 1;
        }

        Piece add(String kind, String name, String prefix, KtDeclaration node, PsiElement sig) {
            Piece p = new Piece();
            p.kind = kind;
            p.name = name;
            p.qualname = prefix.isEmpty() ? name : prefix + "::" + name;
            p.start = line(node.getTextRange().getStartOffset());
            p.sig = line((sig != null ? sig : node).getTextRange().getStartOffset());
            p.end = line(Math.max(node.getTextRange().getStartOffset(), node.getTextRange().getEndOffset() - 1));
            p.test = testFile;
            for (KtAnnotationEntry a : node.getAnnotationEntries()) {
                String s = shortName(a);
                if (s.equals("Test") || s.equals("Before") || s.equals("After")
                        || s.equals("BeforeClass") || s.equals("AfterClass")) p.test = true;
            }
            pieces.add(p);
            return p;
        }

        void call(Piece owner, String name, String qual, PsiElement at, String kind) {
            owner.calls.add("{\"name\":" + json(name) + ",\"qual\":" + json(qual) + ",\"line\":"
                    + line(at.getTextRange().getStartOffset()) + ",\"kind\":\"" + kind + "\"}");
        }

        static final Pattern PACKAGED = Pattern.compile("(?:[a-z]\\w*\\.)+([A-Z]\\w*[a-z]\\w*)");

        /** Lambdas of these calls keep the `this` of the code around them. */
        static final Set<String> SAME_THIS = Set.of("let", "also", "forEach", "forEachIndexed", "map",
                "mapNotNull", "filter", "any", "all", "find", "firstOrNull", "count", "takeIf", "onSuccess",
                "onFailure", "synchronized", "runCatching", "repeat", "thread", "post", "postDelayed", "launch");

        /** May a plain call here mean a method of another object than the enclosing class? */
        static boolean otherReceiver(PsiElement at) {
            for (PsiElement p = at.getParent(); p != null; p = p.getParent()) {
                if (p instanceof KtLambdaExpression) {
                    PsiElement up = p.getParent();
                    while (up != null && !(up instanceof KtCallExpression) && !(up instanceof KtDeclaration
                            && !(up instanceof KtFunctionLiteral))) {
                        up = up.getParent();
                    }
                    if (!(up instanceof KtCallExpression c && c.getCalleeExpression() != null
                            && SAME_THIS.contains(c.getCalleeExpression().getText()))) return true;
                } else if (p instanceof KtObjectDeclaration o && o.getParent() instanceof KtObjectLiteralExpression
                        && o.getSuperTypeListEntries().stream().anyMatch(e -> e instanceof KtSuperTypeCallEntry)) {
                    return true; // inherits from a class whose methods we do not see
                } else if (p instanceof KtNamedFunction f && f.getReceiverTypeReference() != null) {
                    return true; // extension function
                }
            }
            return false;
        }

        /** Is the name a `val` of an enclosing block that holds a lambda? */
        static boolean isLocalLambda(PsiElement at, String name) {
            for (PsiElement p = at.getParent(); p != null; p = p.getParent()) {
                if (!(p instanceof KtBlockExpression block)) continue;
                for (KtExpression s : block.getStatements()) {
                    if (s.getTextRange().getStartOffset() >= at.getTextRange().getStartOffset()) break;
                    if (s instanceof KtProperty v && name.equals(v.getName())
                            && v.getInitializer() instanceof KtLambdaExpression) return true;
                }
            }
            return false;
        }

        void walk(PsiElement node, Piece owner, String prefix) {
            if (node instanceof KtImportDirective || node instanceof KtPackageDirective) return;
            Piece next = owner;
            String inner = prefix;
            if (node instanceof KtNamedFunction f && f.getName() != null) {
                next = add("function", f.getName(), prefix, f, f.getNameIdentifier());
                next.entry = entry(f);
                next.test |= owner.test;
                inner = next.qualname;
            } else if (node instanceof KtSecondaryConstructor c) {
                // calls name the class, not "constructor"
                next = add("function", "constructor", prefix, c, c.getConstructorKeyword());
                next.name = c.getContainingClassOrObject().getName();
            } else if (node instanceof KtClassOrObject c && !(node instanceof KtEnumEntry)
                    && !(node.getParent() instanceof KtObjectLiteralExpression)) {
                boolean companion = c instanceof KtObjectDeclaration o && o.isCompanion();
                String name = c.getName() != null ? c.getName() : "Companion";
                next = add("type", name, prefix, c, c.getNameIdentifier());
                if (!companion) inner = next.qualname;
            } else if (node instanceof KtTypeAlias t && t.getName() != null) {
                next = add("type", t.getName(), prefix, t, t.getNameIdentifier());
            } else if (node instanceof KtProperty p && p.getName() != null && isConstant(p)) {
                next = add("const", p.getName(), prefix, p, p.getNameIdentifier());
            } else if (node instanceof KtCallExpression c
                    && c.getCalleeExpression() instanceof KtSimpleNameExpression callee) {
                PsiElement parent = c.getParent();
                String name = callee.getReferencedName();
                if (parent instanceof KtQualifiedExpression q && q.getSelectorExpression() == c) {
                    KtExpression receiver = q.getReceiverExpression();
                    String text = receiver instanceof KtSimpleNameExpression s ? s.getReferencedName() : null;
                    if (text != null && Character.isUpperCase(text.charAt(0))) {
                        call(owner, name, text + "::" + name, callee, "path");
                    } else {
                        boolean onThis = receiver instanceof KtThisExpression t && t.getTargetLabel() == null
                                && !otherReceiver(c);
                        String full = onThis ? "this." + name : null;
                        // dk.maarse.app.Node.label(): a class named with its package
                        Matcher m = PACKAGED.matcher(receiver.getText());
                        if (m.matches()) full = m.group(1) + "." + name;
                        call(owner, name, full, callee, "method");
                    }
                } else if (isLocalLambda(c, name)) {
                    call(owner, name, null, callee, "local");
                } else {
                    call(owner, name, null, callee, "free");
                    if (otherReceiver(c)) {
                        int last = owner.calls.size() - 1;
                        String entry = owner.calls.get(last);
                        owner.calls.set(last, entry.substring(0, entry.length() - 1) + ",\"recv\":true}");
                    }
                }
            } else if (node instanceof KtCallableReferenceExpression r) {
                String name = r.getCallableReference().getReferencedName();
                KtExpression receiver = r.getReceiverExpression();
                String qual = receiver instanceof KtSimpleNameExpression s
                        && Character.isUpperCase(s.getReferencedName().charAt(0))
                        ? s.getReferencedName() + "::" + name : null;
                call(owner, name, qual, r.getCallableReference(), "ref");
            } else if (node instanceof KtBinaryExpression b
                    && b.getOperationReference().getReferencedNameElementType() == KtTokens.IDENTIFIER) {
                call(owner, b.getOperationReference().getReferencedName(), null,
                        b.getOperationReference(), "method");
            }
            for (PsiElement child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
                walk(child, next, inner);
            }
        }
    }

    static boolean isConstant(KtProperty p) {
        if (p.isLocal()) return false;
        if (p.isTopLevel() || p.hasModifier(KtTokens.CONST_KEYWORD)) return true;
        return p.getParent() != null && p.getParent().getParent() instanceof KtObjectDeclaration o
                && !(o.getParent() instanceof KtObjectLiteralExpression);
    }

    static String shortName(KtAnnotationEntry a) {
        return a.getShortName() == null ? "" : a.getShortName().asString();
    }

    static String entry(KtNamedFunction f) {
        for (KtAnnotationEntry a : f.getAnnotationEntries()) {
            String s = shortName(a);
            if (s.equals("JavascriptInterface")) return "event-handler";
            if (s.equals("Preview")) return "android-framework";
        }
        if (f.isTopLevel() && "main".equals(f.getName())) return "main";
        // operators are called through their symbol, not their name
        if (f.hasModifier(KtTokens.OVERRIDE_KEYWORD) || f.hasModifier(KtTokens.OPERATOR_KEYWORD)) {
            return "override";
        }
        return null;
    }

    static String json(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    static String parse(KtPsiFactory factory, String path, String text) {
        KtFile file = factory.createFile(path.substring(path.lastIndexOf('/') + 1), text);
        Walk walk = new Walk(text, TEST_PATH.matcher(path).find());
        Piece top = new Piece();
        top.kind = "module";
        top.name = top.qualname = "<top>";
        top.start = top.sig = 1;
        top.end = Math.max(1, walk.lineStarts.length - (text.endsWith("\n") ? 1 : 0));
        top.test = walk.testFile;
        walk.pieces.add(top);
        List<String> errors = new ArrayList<>();
        errorsOf(file, walk, errors);
        walk.walk(file, top, "");
        StringBuilder out = new StringBuilder("{\"pieces\":[");
        for (int i = 0; i < walk.pieces.size(); i++) {
            Piece p = walk.pieces.get(i);
            if (i > 0) out.append(',');
            out.append("{\"kind\":").append(json(p.kind)).append(",\"name\":").append(json(p.name))
                    .append(",\"qualname\":").append(json(p.qualname)).append(",\"start\":").append(p.start)
                    .append(",\"sig\":").append(p.sig).append(",\"end\":").append(p.end)
                    .append(",\"test\":").append(p.test).append(",\"entry\":").append(json(p.entry))
                    .append(",\"cfg\":null,\"calls\":[").append(String.join(",", p.calls)).append("]}");
        }
        return out.append("],\"errors\":[").append(String.join(",", errors)).append("]}").toString();
    }

    static void errorsOf(PsiElement node, Walk walk, List<String> errors) {
        if (node instanceof PsiErrorElement e && errors.size() < 5) {
            errors.add(json("line " + walk.line(e.getTextRange().getStartOffset()) + ": "
                    + e.getErrorDescription()));
        }
        for (PsiElement c = node.getFirstChild(); c != null; c = c.getNextSibling()) {
            errorsOf(c, walk, errors);
        }
    }

    public static void main(String[] args) throws Exception {
        var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintStream out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        Path root = Path.of(in.readLine());
        var disposable = Disposer.newDisposable();
        var env = KotlinCoreEnvironment.createForProduction(
                disposable, new CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES);
        var factory = new KtPsiFactory(env.getProject(), false);
        Set<String> seen = new HashSet<>();
        out.print('{');
        String path;
        while ((path = in.readLine()) != null) {
            if (path.isEmpty() || !seen.add(path)) continue;
            String result;
            try {
                String text = Files.readString(root.resolve(path), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n").replace('\r', '\n');
                if (text.startsWith("\uFEFF")) text = text.substring(1);
                result = parse(factory, path, text);
            } catch (Exception | StackOverflowError e) {
                result = "{\"pieces\":[],\"errors\":[" + json(e.toString()) + "]}";
            }
            if (seen.size() > 1) out.print(',');
            out.print(json(path) + ":" + result);
        }
        out.print('}');
        out.flush();
        Disposer.dispose(disposable);
    }
}
