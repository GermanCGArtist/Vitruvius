package dev.vitruvius.editor.workbench;

import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * A small Python interpreter for the Python node: the language people know from Houdini's Python SOP, run inside the
 * mod with no install and no access to files, the network or Java. It covers what scripts that make blocks need:
 * numbers (int and float), strings, lists, tuples, dicts, {@code if/elif/else}, {@code for/while} with
 * {@code break/continue}, {@code def} with defaults and {@code return}, {@code global}, list comprehensions,
 * conditional expressions, slicing, {@code import math} / {@code random} and the usual built-ins. Every run has a
 * step budget so an endless loop ends with an error instead of freezing the game.
 */
public final class PyScript {
    /** An error in a script, with the line it happened on. */
    public static final class PyError extends IllegalArgumentException {
        public final int line;
        PyError(int line, String message) { super("Line " + line + ": " + message); this.line = line; }
    }

    /** A built-in function. */
    @FunctionalInterface public interface Builtin { Object call(List<Object> args, Map<String,Object> kwargs); }

    /** An object with attributes (modules, geometry): attributes are values or bound built-ins. */
    public interface PyObject {
        Object NO_FAST_CALL = new Object();
        Object attribute(String name);
        String typeName();
        default Object callMethod(String name, List<Object> args) { return NO_FAST_CALL; }
    }

    private static final int BOX_MIN = -512, BOX_MAX = 511;
    private static final Long[] LONG_CACHE = initLongCache();
    private static Long[] initLongCache() {
        Long[] arr = new Long[BOX_MAX - BOX_MIN + 1];
        for (int i = 0; i < arr.length; i++) arr[i] = (long) (BOX_MIN + i);
        return arr;
    }
    static Long boxed(long v) {
        return v >= BOX_MIN && v <= BOX_MAX ? LONG_CACHE[(int) (v - BOX_MIN)] : Long.valueOf(v);
    }

    /** Immutable Python tuple backed directly by an array with a cached hash code for fast dict/set keys. */
    public static final class Tuple {
        final Object[] data;
        private final int hash;
        private List<Object> view;

        public Tuple(List<Object> items) {
            this(items.toArray(), true);
        }

        private Tuple(Object[] data, boolean trusted) {
            this.data = trusted ? data : data.clone();
            int h = 1;
            for (Object o : this.data) h = 31 * h + (o == null ? 0 : o.hashCode());
            this.hash = h;
        }

        static Tuple of(Object a, Object b) { return new Tuple(new Object[]{a, b}, true); }
        static Tuple of(Object a, Object b, Object c) { return new Tuple(new Object[]{a, b, c}, true); }
        static Tuple of(Object a, Object b, Object c, Object d) { return new Tuple(new Object[]{a, b, c, d}, true); }
        static Tuple ofTrusted(Object[] data) { return new Tuple(data, true); }

        public List<Object> items() {
            List<Object> v = view;
            if (v == null) {
                v = new ArrayView(data);
                view = v;
            }
            return v;
        }

        int size() { return data.length; }
        Object get(int index) { return data[index]; }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Tuple other) || hash != other.hash || data.length != other.data.length) return false;
            for (int i = 0; i < data.length; i++) {
                if (!Objects.equals(data[i], other.data[i])) return false;
            }
            return true;
        }

        @Override public int hashCode() { return hash; }

        @Override public String toString() { return "Tuple[items=" + items() + "]"; }

        private static final class ArrayView extends AbstractList<Object> implements RandomAccess {
            private final Object[] arr;
            ArrayView(Object[] arr) { this.arr = arr; }
            @Override public Object get(int index) { return arr[index]; }
            @Override public int size() { return arr.length; }
        }
    }

    public static final class Module implements PyObject {
        final String name;
        final Map<String,Object> members = new LinkedHashMap<>();
        Module(String name) { this.name = name; }
        @Override public Object attribute(String attr) {
            if (!members.containsKey(attr)) throw new IllegalArgumentException("module '" + name + "' has no attribute '" + attr + "'");
            return members.get(attr);
        }
        @Override public String typeName() { return "module"; }
    }

    private record Function(String name, List<String> params, List<Expr> defaults, List<Stmt> body, Map<String,Object> globals) {}
    private record Bound(Object self, String name) {}

    // ------------------------------------------------------------------ lexer

    private enum T { NAME, NUMBER, STRING, OP, NEWLINE, INDENT, DEDENT, EOF }
    private record Token(T type, String text, Object value, int line) {}

    private static final List<String> OPS = List.of("**=", "//=", ">>=", "<<=", "**", "//", "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=",
            "->", "<<", ">>", "+", "-", "*", "/", "%", "<", ">", "=", "(", ")", "[", "]", "{", "}", ",", ":", ".", ";", "&", "|", "^", "~");

    private static List<Token> lex(String src) {
        List<Token> out = new ArrayList<>();
        // Share identifier strings for fast identity matches in hot scope lookups.
        Map<String,String> names = new HashMap<>();
        Deque<Integer> indents = new ArrayDeque<>(List.of(0));
        String[] lines = src.replace("\t", "    ").split("\r?\n", -1);
        int depth = 0;
        boolean carry = false;
        for (int ln = 0; ln < lines.length; ln++) {
            String line = lines[ln];
            int lineNo = ln + 1, i = 0;
            if (depth == 0 && !carry) {
                int col = 0;
                while (col < line.length() && line.charAt(col) == ' ') col++;
                if (col == line.length() || line.charAt(col) == '#') continue;
                if (col > indents.peek()) { indents.push(col); out.add(new Token(T.INDENT, "", null, lineNo)); }
                while (col < indents.peek()) {
                    indents.pop();
                    out.add(new Token(T.DEDENT, "", null, lineNo));
                    if (col > indents.peek()) throw new PyError(lineNo, "unindent does not match any outer indentation level");
                }
                i = col;
            }
            boolean continued = false;
            while (i < line.length()) {
                char c = line.charAt(i);
                if (c == ' ') { i++; continue; }
                if (c == '#') break;
                if (c == '\\' && i == line.length() - 1) { continued = true; break; }
                if (Character.isLetter(c) || c == '_') {
                    int j = i;
                    while (j < line.length() && (Character.isLetterOrDigit(line.charAt(j)) || line.charAt(j) == '_')) j++;
                    String word = line.substring(i, j);
                    if ((word.equals("f") || word.equals("r") || word.equals("F") || word.equals("R")) && j < line.length()
                            && (line.charAt(j) == '"' || line.charAt(j) == '\'')) {
                        i = string(line, j, lineNo, out, word.equalsIgnoreCase("f"), word.equalsIgnoreCase("r"));
                        continue;
                    }
                    out.add(new Token(T.NAME, names.computeIfAbsent(word, key -> key), null, lineNo));
                    i = j;
                    continue;
                }
                if (Character.isDigit(c) || (c == '.' && i + 1 < line.length() && Character.isDigit(line.charAt(i + 1)))) {
                    int j = i;
                    boolean real = false;
                    if (c == '0' && j + 1 < line.length() && (line.charAt(j + 1) == 'x' || line.charAt(j + 1) == 'X')) {
                        j += 2;
                        while (j < line.length() && (Character.digit(line.charAt(j), 16) >= 0 || line.charAt(j) == '_')) j++;
                        out.add(new Token(T.NUMBER, line.substring(i, j), Long.parseLong(line.substring(i + 2, j).replace("_", ""), 16), lineNo));
                        i = j;
                        continue;
                    }
                    while (j < line.length() && (Character.isDigit(line.charAt(j)) || line.charAt(j) == '_')) j++;
                    if (j < line.length() && line.charAt(j) == '.') { real = true; j++; while (j < line.length() && Character.isDigit(line.charAt(j))) j++; }
                    if (j < line.length() && (line.charAt(j) == 'e' || line.charAt(j) == 'E')) {
                        int k = j + 1;
                        if (k < line.length() && (line.charAt(k) == '+' || line.charAt(k) == '-')) k++;
                        if (k < line.length() && Character.isDigit(line.charAt(k))) {
                            real = true; j = k;
                            while (j < line.length() && Character.isDigit(line.charAt(j))) j++;
                        }
                    }
                    String text = line.substring(i, j).replace("_", "");
                    Object v;
                    try { v = real ? (Object) Double.parseDouble(text) : (Object) Long.parseLong(text); }
                    catch (NumberFormatException e) { throw new PyError(lineNo, "bad number " + text); }
                    out.add(new Token(T.NUMBER, text, v, lineNo));
                    i = j;
                    continue;
                }
                if (c == '"' || c == '\'') { i = string(line, i, lineNo, out, false, false); continue; }
                String op = null;
                for (String o : OPS) if (line.startsWith(o, i)) { op = o; break; }
                if (op == null) throw new PyError(lineNo, "unexpected character '" + c + "'");
                if (op.equals("(") || op.equals("[") || op.equals("{")) depth++;
                if (op.equals(")") || op.equals("]") || op.equals("}")) depth = Math.max(0, depth - 1);
                out.add(new Token(T.OP, op, null, lineNo));
                i += op.length();
            }
            if (depth == 0 && !continued && !out.isEmpty() && out.getLast().type() != T.NEWLINE
                    && out.getLast().type() != T.INDENT && out.getLast().type() != T.DEDENT)
                out.add(new Token(T.NEWLINE, "", null, lineNo));
            carry = continued;
        }
        int last = lines.length;
        if (!out.isEmpty() && out.getLast().type() != T.NEWLINE) out.add(new Token(T.NEWLINE, "", null, last));
        while (indents.size() > 1) { indents.pop(); out.add(new Token(T.DEDENT, "", null, last)); }
        out.add(new Token(T.EOF, "", null, last));
        return out;
    }

    private static int string(String line, int i, int lineNo, List<Token> out, boolean format, boolean raw) {
        char q = line.charAt(i);
        StringBuilder sb = new StringBuilder();
        int j = i + 1;
        while (true) {
            if (j >= line.length()) throw new PyError(lineNo, "unterminated string (strings stay on one line)");
            char c = line.charAt(j);
            if (c == q) break;
            if (c == '\\' && !raw && j + 1 < line.length()) {
                char e = line.charAt(++j);
                sb.append(switch (e) { case 'n' -> '\n'; case 't' -> '\t'; case '0' -> '\0'; default -> e; });
            } else sb.append(c);
            j++;
        }
        out.add(new Token(T.STRING, format ? "f" : "", sb.toString(), lineNo));
        return j + 1;
    }

    // ------------------------------------------------------------------ syntax tree

    private sealed interface Expr permits Const, Name, ListExpr, TupleExpr, DictExpr, Unary, Binary, Logic, Not, Compare, Call, Attr,
            Index, Slice, IfExpr, Comp, FString, Lambda {}
    private record Const(Object value) implements Expr {}
    private record Name(String name, int line) implements Expr {}
    private record ListExpr(List<Expr> items) implements Expr {}
    private record TupleExpr(List<Expr> items) implements Expr {}
    private record DictExpr(List<Expr> keys, List<Expr> values) implements Expr {}
    private record Unary(String op, Expr e) implements Expr {}
    private record Binary(String op, Expr l, Expr r, int line) implements Expr {}
    private record Logic(boolean and, Expr l, Expr r) implements Expr {}
    private record Not(Expr e) implements Expr {}
    private record Compare(List<String> ops, List<Expr> items, int line) implements Expr {}
    private record Call(Expr fn, List<Expr> args, Map<String,Expr> kwargs, int line) implements Expr {}
    private record Attr(Expr obj, String name, int line) implements Expr {}
    private record Index(Expr obj, Expr index, int line) implements Expr {}
    private record Slice(Expr lo, Expr hi, Expr step) implements Expr {}
    private record IfExpr(Expr cond, Expr then, Expr otherwise) implements Expr {}
    private record Comp(boolean dict, Expr key, Expr elt, List<Expr> targets, List<Expr> iters, List<List<Expr>> conds) implements Expr {}
    private record FString(List<Object> parts) implements Expr {}
    private record Lambda(List<String> params, Expr body) implements Expr {}

    private sealed interface Stmt permits ExprStmt, Assign, AugAssign, If, While, For, Jump, Return, Def, Global, Import, Pass, Del {}
    private record ExprStmt(Expr e, int line) implements Stmt {}
    private record Assign(List<Expr> targets, Expr value, int line) implements Stmt {}
    private record AugAssign(Expr target, String op, Expr value, int line) implements Stmt {}
    private record If(Expr cond, List<Stmt> body, List<Stmt> orelse, int line) implements Stmt {}
    private record While(Expr cond, List<Stmt> body, int line) implements Stmt {}
    private record For(Expr target, Expr iter, List<Stmt> body, int line) implements Stmt {}
    private record Jump(boolean isBreak, int line) implements Stmt {}
    private record Return(Expr value, int line) implements Stmt {}
    private record Def(String name, List<String> params, List<Expr> defaults, List<Stmt> body, int line) implements Stmt {}
    private record Global(List<String> names, int line) implements Stmt {}
    private record Import(String module, String alias, List<String> names, int line) implements Stmt {}
    private record Pass(int line) implements Stmt {}
    private record Del(Expr target, int line) implements Stmt {}

    // ------------------------------------------------------------------ parser

    private static final class Parser {
        final List<Token> t;
        int p;
        Parser(List<Token> t) { this.t = t; }

        Token peek() { return t.get(p); }
        Token next() { return t.get(p++); }
        boolean at(String op) { Token k = peek(); return (k.type() == T.OP || k.type() == T.NAME) && k.text().equals(op); }
        boolean eat(String op) { if (at(op)) { p++; return true; } return false; }
        Token expect(String op) {
            if (!at(op)) throw new PyError(peek().line(), "expected '" + op + "' but found " + describe(peek()));
            return next();
        }
        static String describe(Token k) {
            return switch (k.type()) { case NEWLINE -> "end of line"; case EOF -> "end of script"; case INDENT -> "indent";
                case DEDENT -> "dedent"; default -> "'" + (k.value() instanceof String s ? s : k.text()) + "'"; };
        }
        String name() {
            Token k = next();
            if (k.type() != T.NAME || KEYWORDS.contains(k.text())) throw new PyError(k.line(), "expected a name but found " + describe(k));
            return k.text();
        }

        List<Stmt> program() {
            List<Stmt> out = new ArrayList<>();
            while (peek().type() != T.EOF) {
                if (peek().type() == T.NEWLINE) { p++; continue; }
                if (peek().type() == T.INDENT) throw new PyError(peek().line(), "unexpected indent");
                statement(out);
            }
            return out;
        }

        List<Stmt> block() {
            expect(":");
            List<Stmt> out = new ArrayList<>();
            if (peek().type() != T.NEWLINE) { simpleLine(out); return out; }
            next();
            if (peek().type() != T.INDENT) throw new PyError(peek().line(), "expected an indented block");
            next();
            while (peek().type() != T.DEDENT && peek().type() != T.EOF) {
                if (peek().type() == T.NEWLINE) { p++; continue; }
                statement(out);
            }
            if (peek().type() == T.DEDENT) next();
            return out;
        }

        void statement(List<Stmt> out) {
            Token k = peek();
            int line = k.line();
            if (k.type() == T.NAME) switch (k.text()) {
                case "if" -> { next(); out.add(ifRest(line)); return; }
                case "while" -> { next(); Expr c = expr(); out.add(new While(c, block(), line)); return; }
                case "for" -> {
                    next();
                    Expr target = targetList();
                    expect("in");
                    Expr iter = exprList();
                    out.add(new For(target, iter, block(), line));
                    return;
                }
                case "def" -> {
                    next();
                    String name = name();
                    expect("(");
                    List<String> params = new ArrayList<>();
                    List<Expr> defaults = new ArrayList<>();
                    while (!at(")")) {
                        params.add(name());
                        if (eat("=")) defaults.add(expr());
                        else if (!defaults.isEmpty()) throw new PyError(line, "non-default argument follows default argument");
                        if (!eat(",")) break;
                    }
                    expect(")");
                    if (eat("->")) expr();
                    out.add(new Def(name, params, defaults, block(), line));
                    return;
                }
                default -> {}
            }
            simpleLine(out);
        }

        Stmt ifRest(int line) {
            Expr c = expr();
            List<Stmt> body = block();
            List<Stmt> orelse = List.of();
            if (at("elif")) { int l = next().line(); orelse = List.of(ifRest(l)); }
            else if (at("else")) { next(); orelse = block(); }
            return new If(c, body, orelse, line);
        }

        void simpleLine(List<Stmt> out) {
            out.add(simple());
            while (eat(";")) { if (peek().type() == T.NEWLINE || peek().type() == T.EOF) break; out.add(simple()); }
            if (peek().type() == T.NEWLINE) next();
            else if (peek().type() != T.EOF && peek().type() != T.DEDENT)
                throw new PyError(peek().line(), "unexpected " + describe(peek()));
        }

        Stmt simple() {
            Token k = peek();
            int line = k.line();
            if (k.type() == T.NAME) switch (k.text()) {
                case "pass" -> { next(); return new Pass(line); }
                case "break" -> { next(); return new Jump(true, line); }
                case "continue" -> { next(); return new Jump(false, line); }
                case "return" -> {
                    next();
                    Expr v = peek().type() == T.NEWLINE || at(";") || peek().type() == T.EOF ? null : exprList();
                    return new Return(v, line);
                }
                case "global", "nonlocal" -> {
                    next();
                    List<String> names = new ArrayList<>(List.of(name()));
                    while (eat(",")) names.add(name());
                    return new Global(names, line);
                }
                case "del" -> { next(); return new Del(expr(), line); }
                case "import" -> {
                    next();
                    String module = dotted();
                    String alias = eat("as") ? name() : null;
                    return new Import(module, alias, null, line);
                }
                case "from" -> {
                    next();
                    String module = dotted();
                    expect("import");
                    List<String> names = new ArrayList<>();
                    if (eat("*")) names.add("*");
                    else {
                        boolean paren = eat("(");
                        do { names.add(name()); if (eat("as")) throw new PyError(line, "'import ... as' inside 'from' is not supported"); } while (eat(","));
                        if (paren) expect(")");
                    }
                    return new Import(module, null, names, line);
                }
                case "assert" -> {
                    next();
                    Expr c = expr();
                    Expr msg = eat(",") ? expr() : new Const("assertion failed");
                    return new If(new Not(c), List.of(new ExprStmt(new Call(new Name("__fail", line), List.of(msg), Map.of(), line), line)), List.of(), line);
                }
                default -> {}
            }
            Expr first = exprList();
            for (String aug : List.of("+=", "-=", "*=", "/=", "//=", "%=", "**=")) {
                if (eat(aug)) return new AugAssign(first, aug.substring(0, aug.length() - 1), exprList(), line);
            }
            if (at("=")) {
                List<Expr> targets = new ArrayList<>(List.of(first));
                Expr value = null;
                while (eat("=")) { value = exprList(); targets.add(value); }
                targets.removeLast();
                for (Expr target : targets) checkTarget(target, line);
                return new Assign(targets, value, line);
            }
            return new ExprStmt(first, line);
        }

        static void checkTarget(Expr e, int line) {
            if (e instanceof Name || e instanceof Index || e instanceof Attr) return;
            if (e instanceof TupleExpr(List<Expr> items)) { for (Expr i : items) checkTarget(i, line); return; }
            if (e instanceof ListExpr(List<Expr> items)) { for (Expr i : items) checkTarget(i, line); return; }
            throw new PyError(line, "cannot assign to this expression");
        }

        String dotted() {
            StringBuilder sb = new StringBuilder(name());
            while (eat(".")) sb.append('.').append(name());
            return sb.toString();
        }

        /** The target of a for loop: names separated by commas, without "in" being read as an operator. */
        Expr targetList() {
            List<Expr> items = new ArrayList<>();
            boolean comma = false;
            do {
                if (at("in")) break;
                items.add(primary());
            } while ((comma = eat(",")) && !at("in"));
            for (Expr e : items) checkTarget(e, peek().line());
            return items.size() == 1 && !comma ? items.getFirst() : new TupleExpr(items);
        }

        Expr exprList() {
            Expr first = expr();
            if (!at(",")) return first;
            List<Expr> items = new ArrayList<>(List.of(first));
            while (eat(",")) {
                if (endOfList()) break;
                items.add(expr());
            }
            return new TupleExpr(items);
        }

        boolean endOfList() {
            Token k = peek();
            return k.type() == T.NEWLINE || k.type() == T.EOF || at("=") || at(")") || at("]") || at("}") || at(":") || at(";");
        }

        Expr expr() {
            if (at("lambda")) {
                next();
                List<String> params = new ArrayList<>();
                while (!at(":")) { params.add(name()); if (!eat(",")) break; }
                expect(":");
                return new Lambda(params, expr());
            }
            Expr e = or();
            if (at("if")) {
                next();
                Expr cond = or();
                expect("else");
                return new IfExpr(cond, e, expr());
            }
            return e;
        }

        Expr or() { Expr l = and(); while (eat("or")) l = new Logic(false, l, and()); return l; }
        Expr and() { Expr l = not(); while (eat("and")) l = new Logic(true, l, not()); return l; }
        Expr not() { return eat("not") ? new Not(not()) : comparison(); }

        Expr comparison() {
            int line = peek().line();
            Expr first = bitOr();
            List<String> ops = new ArrayList<>();
            List<Expr> items = new ArrayList<>(List.of(first));
            while (true) {
                String op = null;
                if (at("==") || at("!=") || at("<") || at(">") || at("<=") || at(">=")) op = next().text();
                else if (at("in")) { next(); op = "in"; }
                else if (at("not") && t.get(p + 1).text().equals("in")) { p += 2; op = "not in"; }
                else if (at("is")) { next(); op = eat("not") ? "is not" : "is"; }
                if (op == null) break;
                ops.add(op);
                items.add(bitOr());
            }
            return ops.isEmpty() ? first : new Compare(ops, items, line);
        }

        Expr bitOr() { Expr l = bitXor(); while (at("|")) { int ln = next().line(); l = new Binary("|", l, bitXor(), ln); } return l; }
        Expr bitXor() { Expr l = bitAnd(); while (at("^")) { int ln = next().line(); l = new Binary("^", l, bitAnd(), ln); } return l; }
        Expr bitAnd() { Expr l = shift(); while (at("&")) { int ln = next().line(); l = new Binary("&", l, shift(), ln); } return l; }
        Expr shift() { Expr l = arith(); while (at("<<") || at(">>")) { Token k = next(); l = new Binary(k.text(), l, arith(), k.line()); } return l; }
        Expr arith() { Expr l = term(); while (at("+") || at("-")) { Token k = next(); l = new Binary(k.text(), l, term(), k.line()); } return l; }
        Expr term() {
            Expr l = factor();
            while (at("*") || at("/") || at("//") || at("%")) { Token k = next(); l = new Binary(k.text(), l, factor(), k.line()); }
            return l;
        }
        Expr factor() {
            if (at("-") || at("+") || at("~")) { String op = next().text(); return new Unary(op, factor()); }
            return power();
        }
        Expr power() {
            Expr base = primary();
            if (at("**")) { int ln = next().line(); return new Binary("**", base, factor(), ln); }
            return base;
        }

        Expr primary() {
            Expr e = atom();
            while (true) {
                int line = peek().line();
                if (eat("(")) {
                    List<Expr> args = new ArrayList<>();
                    Map<String,Expr> kwargs = new LinkedHashMap<>();
                    while (!at(")")) {
                        if (peek().type() == T.NAME && t.get(p + 1).text().equals("=") && t.get(p + 1).type() == T.OP) {
                            String k = name(); next();
                            kwargs.put(k, expr());
                        } else {
                            if (!kwargs.isEmpty()) throw new PyError(line, "positional argument follows keyword argument");
                            Expr arg = expr();
                            if (at("for")) arg = comprehension(false, null, arg, ")");
                            args.add(arg);
                        }
                        if (!eat(",")) break;
                    }
                    expect(")");
                    e = new Call(e, args, kwargs, line);
                } else if (eat("[")) {
                    Expr lo = at(":") ? null : expr();
                    if (eat(":")) {
                        Expr hi = at("]") || at(":") ? null : expr();
                        Expr step = eat(":") && !at("]") ? expr() : null;
                        expect("]");
                        e = new Index(e, new Slice(lo, hi, step), line);
                    } else {
                        if (at(",")) { List<Expr> items = new ArrayList<>(List.of(lo)); while (eat(",")) { if (at("]")) break; items.add(expr()); } lo = new TupleExpr(items); }
                        expect("]");
                        e = new Index(e, lo, line);
                    }
                } else if (eat(".")) {
                    e = new Attr(e, name(), line);
                } else return e;
            }
        }

        Expr atom() {
            Token k = next();
            switch (k.type()) {
                case NUMBER -> { return new Const(k.value()); }
                case STRING -> {
                    StringBuilder sb = new StringBuilder();
                    boolean format = k.text().equals("f");
                    List<Object> parts = new ArrayList<>();
                    if (format) addFormat(parts, (String) k.value(), k.line());
                    else sb.append((String) k.value());
                    while (peek().type() == T.STRING) {               // "a" "b" joins
                        Token more = next();
                        if (more.text().equals("f")) { format = true; if (!sb.isEmpty()) { parts.add(sb.toString()); sb.setLength(0); } addFormat(parts, (String) more.value(), more.line()); }
                        else if (format) parts.add(more.value());
                        else sb.append((String) more.value());
                    }
                    return format ? new FString(parts) : new Const(sb.toString());
                }
                case NAME -> {
                    switch (k.text()) {
                        case "True" -> { return new Const(Boolean.TRUE); }
                        case "False" -> { return new Const(Boolean.FALSE); }
                        case "None" -> { return new Const(null); }
                        default -> {}
                    }
                    if (KEYWORDS.contains(k.text())) throw new PyError(k.line(), "unexpected '" + k.text() + "'");
                    return new Name(k.text(), k.line());
                }
                case OP -> {
                    switch (k.text()) {
                        case "(" -> {
                            if (eat(")")) return new TupleExpr(List.of());
                            Expr first = expr();
                            if (at("for")) return comprehension(false, null, first, ")");
                            if (eat(")")) return first;
                            List<Expr> items = new ArrayList<>(List.of(first));
                            while (eat(",")) { if (at(")")) break; items.add(expr()); }
                            expect(")");
                            return new TupleExpr(items);
                        }
                        case "[" -> {
                            if (eat("]")) return new ListExpr(new ArrayList<>());
                            Expr first = expr();
                            if (at("for")) return comprehension(false, null, first, "]");
                            List<Expr> items = new ArrayList<>(List.of(first));
                            while (eat(",")) { if (at("]")) break; items.add(expr()); }
                            expect("]");
                            return new ListExpr(items);
                        }
                        case "{" -> {
                            List<Expr> keys = new ArrayList<>(), values = new ArrayList<>();
                            if (eat("}")) return new DictExpr(keys, values);
                            Expr key = expr();
                            expect(":");
                            Expr value = expr();
                            if (at("for")) return comprehension(true, key, value, "}");
                            keys.add(key); values.add(value);
                            while (eat(",")) {
                                if (at("}")) break;
                                keys.add(expr()); expect(":"); values.add(expr());
                            }
                            expect("}");
                            return new DictExpr(keys, values);
                        }
                        default -> {}
                    }
                }
                default -> {}
            }
            throw new PyError(k.line(), "unexpected " + describe(k));
        }

        Expr comprehension(boolean dict, Expr key, Expr elt, String close) {
            List<Expr> targets = new ArrayList<>(), iters = new ArrayList<>();
            List<List<Expr>> conds = new ArrayList<>();
            while (eat("for")) {
                targets.add(targetList());
                expect("in");
                iters.add(or());
                List<Expr> c = new ArrayList<>();
                while (eat("if")) c.add(or());
                conds.add(c);
            }
            expect(close);
            return new Comp(dict, key, elt, targets, iters, conds);
        }

        void addFormat(List<Object> parts, String text, int line) {
            int i = 0;
            StringBuilder lit = new StringBuilder();
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c == '{' && i + 1 < text.length() && text.charAt(i + 1) == '{') { lit.append('{'); i += 2; continue; }
                if (c == '}' && i + 1 < text.length() && text.charAt(i + 1) == '}') { lit.append('}'); i += 2; continue; }
                if (c == '{') {
                    int close = text.indexOf('}', i);
                    if (close < 0) throw new PyError(line, "f-string: missing '}'");
                    String inner = text.substring(i + 1, close);
                    String spec = null;
                    int colon = inner.lastIndexOf(':');
                    if (colon > 0 && !inner.substring(colon).contains(")") && !inner.substring(colon).contains("]")) { spec = inner.substring(colon + 1); inner = inner.substring(0, colon); }
                    if (!lit.isEmpty()) { parts.add(lit.toString()); lit.setLength(0); }
                    Parser sub = new Parser(lex(inner));
                    parts.add(new Object[]{sub.expr(), spec});
                    i = close + 1;
                    continue;
                }
                lit.append(c);
                i++;
            }
            if (!lit.isEmpty()) parts.add(lit.toString());
        }
    }

    private static final Set<String> KEYWORDS = Set.of("and", "or", "not", "if", "elif", "else", "for", "while", "in", "is", "def",
            "return", "break", "continue", "pass", "global", "nonlocal", "import", "from", "as", "lambda", "del", "assert", "class",
            "try", "except", "finally", "raise", "with", "yield");

    // ------------------------------------------------------------------ running

    private static final class BreakSignal extends RuntimeException { BreakSignal() { super(null, null, false, false); } }
    private static final class ContinueSignal extends RuntimeException { ContinueSignal() { super(null, null, false, false); } }
    private static final class ReturnSignal extends RuntimeException {
        final Object value;
        ReturnSignal(Object value) { super(null, null, false, false); this.value = value; }
    }
    private static final BreakSignal BREAK = new BreakSignal();
    private static final ContinueSignal CONTINUE = new ContinueSignal();

    private final Map<String,Object> globals = new HashMap<>(64);
    private final Map<String,Object> builtins = new HashMap<>(64);
    private final Map<String,Module> modules = new HashMap<>(8);
    private final StringBuilder printed = new StringBuilder();
    private final long budget;
    private final BooleanSupplier cancelled;
    private long steps;
    private int depth;
    private int line;
    private final Random random;

    public PyScript(long budget, int seed, BooleanSupplier cancelled) {
        this.budget = budget;
        this.cancelled = cancelled == null ? () -> false : cancelled;
        this.random = new Random(seed);
        installBuiltins();
    }

    /** Sets a global variable the script sees. */
    public PyScript set(String name, Object value) { globals.put(name, value); return this; }

    public Object get(String name) { return globals.get(name); }

    /** Adds a built-in function. */
    public PyScript define(String name, Builtin fn) { builtins.put(name, fn); return this; }

    /** What the script printed (at most 20 000 characters). */
    public String printed() { return printed.toString(); }

    // Syntax trees contain only parser data. Globals, defaults and closures belong to each run.
    // Bound both the number of entries and the source retained during live edits.
    private static final LinkedHashMap<String,List<Stmt>> PROGRAMS = new LinkedHashMap<>(16, .75f, true);
    private static int cachedChars;

    private static List<Stmt> parse(String source) {
        if (source.length() > 128_000) return new Parser(lex(source)).program();
        synchronized (PROGRAMS) {
            var hit = PROGRAMS.get(source);
            if (hit != null) return hit;
        }
        // Keep parsing off the lock so unrelated parallel tasks can progress.
        var program = new Parser(lex(source)).program();
        synchronized (PROGRAMS) {
            var hit = PROGRAMS.putIfAbsent(source, program);
            if (hit != null) return hit;
            cachedChars += source.length();
            while (PROGRAMS.size() > 64 || cachedChars > 512_000)
                cachedChars -= PROGRAMS.pollFirstEntry().getKey().length();
        }
        return program;
    }

    /** Parses and runs {@code source}; throws {@link PyError} with a line number. */
    public void run(String source) {
        List<Stmt> program = parse(source);
        try {
            exec(program, globals, null);
        } catch (BreakSignal | ContinueSignal e) {
            throw new PyError(line, "'break' or 'continue' outside a loop");
        } catch (ReturnSignal e) {
            throw new PyError(line, "'return' outside a function");
        } catch (PyError e) {
            throw e;
        } catch (StackOverflowError e) {
            throw new PyError(line, "recursion too deep");
        } catch (java.util.concurrent.CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PyError(line, Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    /** Checks only the syntax; throws {@link PyError}. */
    public static void check(String source) { parse(source); }

    private void tick() {
        if (++steps > budget) throw new IllegalArgumentException("the script ran too long (over " + budget + " steps): an endless loop?");
        if ((steps & 4095) == 0) checkCancellation();
    }

    void checkCancellation() {
        if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Evaluation cancelled");
    }

    private void exec(List<Stmt> body, Map<String,Object> scope, Set<String> globalNames) {
        for (int i = 0; i < body.size(); i++) execOne(body.get(i), scope, globalNames);
    }

    private void execOne(Stmt s, Map<String,Object> scope, Set<String> globalNames) {
        tick();
        switch (s) {
            case ExprStmt(Expr e, int ln) -> { line = ln; eval(e, scope); }
            case Assign(List<Expr> targets, Expr value, int ln) -> {
                line = ln;
                Object v = eval(value, scope);
                for (int i = 0; i < targets.size(); i++) assign(targets.get(i), v, scope, globalNames);
            }
            case AugAssign(Expr target, String op, Expr value, int ln) -> {
                line = ln;
                Object current = eval(target, scope);
                Object v = eval(value, scope);
                if (op.equals("+") && current instanceof List<?> list && !(current instanceof Tuple)) {
                    @SuppressWarnings("unchecked") List<Object> l = (List<Object>) list;
                    for (Object o : iterate(v)) l.add(o);
                } else assign(target, binary(op, current, v), scope, globalNames);
            }
            case If(Expr cond, List<Stmt> b, List<Stmt> orelse, int ln) -> {
                line = ln;
                if (truthy(eval(cond, scope))) exec(b, scope, globalNames);
                else exec(orelse, scope, globalNames);
            }
            case While(Expr cond, List<Stmt> b, int ln) -> {
                line = ln;
                while (truthy(eval(cond, scope))) {
                    tick();
                    try { exec(b, scope, globalNames); }
                    catch (BreakSignal x) { break; }
                    catch (ContinueSignal x) { /* next */ }
                    line = ln;
                }
            }
            case For(Expr target, Expr iter, List<Stmt> b, int ln) -> {
                line = ln;
                Object iterVal = eval(iter, scope);
                if (iterVal instanceof Range r) {
                    long step = r.step(), stop = r.stop(), v = r.start();
                    if (step > 0) {
                        for (; v < stop; v += step) {
                            tick();
                            assign(target, boxed(v), scope, globalNames);
                            try { exec(b, scope, globalNames); }
                            catch (BreakSignal x) { break; }
                            catch (ContinueSignal x) { /* next */ }
                        }
                    } else {
                        for (; v > stop; v += step) {
                            tick();
                            assign(target, boxed(v), scope, globalNames);
                            try { exec(b, scope, globalNames); }
                            catch (BreakSignal x) { break; }
                            catch (ContinueSignal x) { /* next */ }
                        }
                    }
                } else {
                    Iterable<Object> sequence = iterVal instanceof Tuple t ? t.items()
                            : (iter instanceof Call && isFreshListCall(iter) && iterVal instanceof List<?> fl)
                            ? (Iterable<Object>) fl
                            : iterate(iterVal);
                    for (Object item : sequence) {
                        tick();
                        assign(target, item, scope, globalNames);
                        try { exec(b, scope, globalNames); }
                        catch (BreakSignal x) { break; }
                        catch (ContinueSignal x) { /* next */ }
                    }
                }
            }
            case Jump(boolean isBreak, int ln) -> { line = ln; throw isBreak ? BREAK : CONTINUE; }
            case Return(Expr value, int ln) -> { line = ln; throw new ReturnSignal(value == null ? null : eval(value, scope)); }
            case Def(String name, List<String> params, List<Expr> defaults, List<Stmt> b, int ln) -> {
                line = ln;
                List<Expr> evaluated = new ArrayList<>();
                for (Expr d : defaults) evaluated.add(new Const(eval(d, scope)));
                store(name, new Function(name, params, evaluated, b, globals), scope, globalNames);
            }
            case Global(List<String> names, int ln) -> {
                line = ln;
                if (globalNames != null) globalNames.addAll(names);
            }
            case Import(String module, String alias, List<String> names, int ln) -> {
                line = ln;
                Module m = modules.get(module);
                if (m == null) throw new PyError(ln, "no module named '" + module + "' (available: " + String.join(", ", modules.keySet()) + ")");
                if (names == null) store(alias != null ? alias : module, m, scope, globalNames);
                else if (names.equals(List.of("*"))) m.members.forEach((k, v) -> store(k, v, scope, globalNames));
                else for (String n : names) store(n, m.attribute(n), scope, globalNames);
            }
            case Pass(int ln) -> line = ln;
            case Del(Expr target, int ln) -> {
                line = ln;
                switch (target) {
                    case Name(String name, int l) -> {
                        Map<String,Object> where = globalNames != null && globalNames.contains(name) ? globals : scope;
                        if (!where.containsKey(name)) throw new IllegalArgumentException("name '" + name + "' is not defined");
                        where.remove(name);
                    }
                    case Index(Expr obj, Expr index, int l) -> {
                        Object o = eval(obj, scope), i = eval(index, scope);
                        if (o instanceof Map<?,?> map) map.remove(key(i));
                        else if (o instanceof List<?> list && !(o instanceof Tuple)) list.remove(listIndex(list, i));
                        else throw new IllegalArgumentException("cannot delete items of " + type(o));
                    }
                    default -> throw new IllegalArgumentException("cannot delete this");
                }
            }
        }
    }

    private void store(String name, Object value, Map<String,Object> scope, Set<String> globalNames) {
        if (globalNames != null && globalNames.contains(name)) globals.put(name, value);
        else scope.put(name, value);
    }

    @SuppressWarnings("unchecked")
    private void assign(Expr target, Object value, Map<String,Object> scope, Set<String> globalNames) {
        switch (target) {
            case Name(String name, int l) -> store(name, value, scope, globalNames);
            case TupleExpr(List<Expr> items) -> unpack(items, value, scope, globalNames);
            case ListExpr(List<Expr> items) -> unpack(items, value, scope, globalNames);
            case Index(Expr obj, Expr index, int l) -> {
                Object o = eval(obj, scope), i = eval(index, scope);
                if (o instanceof Map<?,?> map) ((Map<Object,Object>) map).put(key(i), value);
                else if (o instanceof List<?> list && !(o instanceof Tuple) && !(list.getClass().getName().contains("Unmodifiable")))
                    ((List<Object>) list).set(listIndex(list, i), value);
                else throw new IllegalArgumentException("'" + type(o) + "' does not support item assignment");
            }
            case Attr(Expr obj, String name, int l) -> throw new IllegalArgumentException("cannot set attribute '" + name + "'");
            default -> throw new IllegalArgumentException("cannot assign to this");
        }
    }

    private void unpack(List<Expr> targets, Object value, Map<String,Object> scope, Set<String> globalNames) {
        if (value instanceof Tuple t) {
            Object[] items = t.data;
            if (items.length != targets.size())
                throw new IllegalArgumentException("cannot unpack " + items.length + " values into " + targets.size() + " names");
            for (int i = 0; i < items.length; i++) assign(targets.get(i), items[i], scope, globalNames);
            return;
        }
        // iterate already snapshots mutable lists and maps before assignment.
        Iterable<Object> sequence = iterate(value);
        List<?> items;
        if (sequence instanceof List<?> list) items = list;
        else {
            var copy = new ArrayList<>();
            sequence.forEach(copy::add);
            items = copy;
        }
        if (items.size() != targets.size())
            throw new IllegalArgumentException("cannot unpack " + items.size() + " values into " + targets.size() + " names");
        for (int i = 0; i < targets.size(); i++) assign(targets.get(i), items.get(i), scope, globalNames);
    }

    private static boolean isFreshListCall(Expr iter) {
        if (iter instanceof Call(Expr fn, List<Expr> args, Map<String,Expr> kw, int ln)) {
            if (fn instanceof Attr(Expr obj, String name, int al)) {
                return name.equals("blocks") || name.equals("positions") || name.equals("group")
                        || name.equals("groups") || name.equals("keys") || name.equals("values")
                        || name.equals("items");
            }
            if (fn instanceof Name(String name, int nl)) {
                return name.equals("list") || name.equals("sorted") || name.equals("reversed")
                        || name.equals("enumerate") || name.equals("zip");
            }
        }
        return false;
    }

    private static final Object MISSING = new Object();

    private Object lookup(String name, Map<String,Object> scope) {
        // Python None is Java null and must still shadow outer scopes.
        Object value = scope.getOrDefault(name, MISSING);
        if (value != MISSING) return value;
        if (scope != globals) {
            value = globals.getOrDefault(name, MISSING);
            if (value != MISSING) return value;
        }
        value = builtins.getOrDefault(name, MISSING);
        if (value != MISSING) return value;
        throw new IllegalArgumentException("name '" + name + "' is not defined");
    }

    @SuppressWarnings("unchecked")
    private Object eval(Expr e, Map<String,Object> scope) {
        switch (e) {
            case Const(Object value) -> { return value; }
            case Name(String name, int l) -> { return lookup(name, scope); }
            case ListExpr(List<Expr> items) -> {
                List<Object> out = new ArrayList<>(items.size());
                for (int i = 0; i < items.size(); i++) out.add(eval(items.get(i), scope));
                return out;
            }
            case TupleExpr(List<Expr> items) -> {
                int sz = items.size();
                if (sz == 2) return Tuple.of(eval(items.get(0), scope), eval(items.get(1), scope));
                if (sz == 3) return Tuple.of(eval(items.get(0), scope), eval(items.get(1), scope), eval(items.get(2), scope));
                if (sz == 4) return Tuple.of(eval(items.get(0), scope), eval(items.get(1), scope), eval(items.get(2), scope), eval(items.get(3), scope));
                Object[] out = new Object[sz];
                for (int i = 0; i < sz; i++) out[i] = eval(items.get(i), scope);
                return Tuple.ofTrusted(out);
            }
            case DictExpr(List<Expr> keys, List<Expr> values) -> {
                Map<Object,Object> out = new LinkedHashMap<>();
                for (int i = 0; i < keys.size(); i++) out.put(key(eval(keys.get(i), scope)), eval(values.get(i), scope));
                return out;
            }
            case Unary(String op, Expr inner) -> {
                Object v = eval(inner, scope);
                return switch (op) {
                    case "-" -> v instanceof Long l ? (Object) (-l) : v instanceof Boolean b ? (Object) (b ? -1L : 0L) : (Object) (-num(v));
                    case "~" -> ~asLong(v);
                    default -> { num(v); yield v instanceof Boolean b ? (Object) (b ? 1L : 0L) : v; }
                };
            }
            case Binary(String op, Expr l, Expr r, int ln) -> { return binary(op, eval(l, scope), eval(r, scope)); }
            case Logic(boolean and, Expr l, Expr r) -> {
                Object left = eval(l, scope);
                return and ? (truthy(left) ? eval(r, scope) : left) : (truthy(left) ? left : eval(r, scope));
            }
            case Not(Expr inner) -> { return !truthy(eval(inner, scope)); }
            case Compare(List<String> ops, List<Expr> items, int ln) -> {
                Object left = eval(items.getFirst(), scope);
                for (int i = 0; i < ops.size(); i++) {
                    Object right = eval(items.get(i + 1), scope);
                    if (!compare(ops.get(i), left, right)) return false;
                    left = right;
                }
                return true;
            }
            case IfExpr(Expr cond, Expr then, Expr otherwise) -> { return truthy(eval(cond, scope)) ? eval(then, scope) : eval(otherwise, scope); }
            case Attr(Expr obj, String name, int ln) -> { return attribute(eval(obj, scope), name); }
            case Index(Expr obj, Expr index, int ln) -> {
                Object o = eval(obj, scope);
                if (index instanceof Slice(Expr lo, Expr hi, Expr step))
                    return slice(o, lo == null ? null : eval(lo, scope), hi == null ? null : eval(hi, scope), step == null ? null : eval(step, scope));
                return item(o, eval(index, scope));
            }
            case Slice s -> throw new IllegalArgumentException("slice outside []");
            case Call(Expr fn, List<Expr> args, Map<String,Expr> kwargs, int ln) -> {
                // Fast-path method calls directly on Attr expressions to avoid allocating Bound objects.
                if (fn instanceof Attr(Expr objExpr, String attrName, int attrLn) && kwargs.isEmpty()) {
                    Object target = eval(objExpr, scope);
                    if (target instanceof List<?> || target instanceof Map<?,?> || target instanceof String || target instanceof Tuple) {
                        int n = args.size();
                        List<Object> values;
                        if (n == 0) values = List.of();
                        else {
                            Object[] arr = new Object[n];
                            for (int i = 0; i < n; i++) arr[i] = eval(args.get(i), scope);
                            values = Arrays.asList(arr);
                        }
                        int saved = line;
                        tick();
                        Object result = method(target, attrName, values, Map.of());
                        line = saved;
                        return result;
                    }
                    if (target instanceof PyObject pyObj) {
                        int n = args.size();
                        List<Object> values;
                        if (n == 0) values = List.of();
                        else {
                            Object[] arr = new Object[n];
                            for (int i = 0; i < n; i++) arr[i] = eval(args.get(i), scope);
                            values = Arrays.asList(arr);
                        }
                        int saved = line;
                        tick();
                        Object fast = pyObj.callMethod(attrName, values);
                        if (fast != PyObject.NO_FAST_CALL) {
                            line = saved;
                            return fast;
                        }
                        Object f = attribute(target, attrName);
                        Object result = call(f, values, Map.of());
                        line = saved;
                        return result;
                    }
                    Object f = attribute(target, attrName);
                    int n = args.size();
                    List<Object> values;
                    if (n == 0) values = List.of();
                    else {
                        Object[] arr = new Object[n];
                        for (int i = 0; i < n; i++) arr[i] = eval(args.get(i), scope);
                        values = Arrays.asList(arr);
                    }
                    int saved = line;
                    Object result = call(f, values, Map.of());
                    line = saved;
                    return result;
                }
                Object f = eval(fn, scope);
                // Bind ordinary positional calls directly, still evaluating all arguments in
                // the caller before ticking the call or entering the callee.
                if (f instanceof Function fun && fun.globals() == globals && kwargs.isEmpty()
                        && args.size() == fun.params().size()) {
                    Map<String,Object> local = new HashMap<>();
                    for (int i = 0; i < args.size(); i++)
                        local.put(fun.params().get(i), eval(args.get(i), scope));
                    int saved = line;
                    tick();
                    Object result = invoke(fun, local);
                    line = saved;
                    return result;
                }
                int n = args.size();
                List<Object> values;
                if (n == 0) values = List.of();
                else if (kwargs.isEmpty()) {
                    Object[] arr = new Object[n];
                    for (int i = 0; i < n; i++) arr[i] = eval(args.get(i), scope);
                    values = Arrays.asList(arr);
                } else {
                    values = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) values.add(eval(args.get(i), scope));
                }
                Map<String,Object> kw = kwargs.isEmpty() ? Map.of() : new LinkedHashMap<>();
                if (!kwargs.isEmpty()) for (var k : kwargs.entrySet()) kw.put(k.getKey(), eval(k.getValue(), scope));
                int saved = line;
                Object result = call(f, values, kw);
                line = saved;
                return result;
            }
            case Comp c -> {
                List<Object> list = new ArrayList<>();
                Map<Object,Object> dict = new LinkedHashMap<>();
                Map<String,Object> inner = new HashMap<>(scope);   // the loop variables do not leak out
                comprehend(c, 0, inner, list, dict);
                return c.dict() ? dict : list;
            }
            case FString(List<Object> parts) -> {
                StringBuilder sb = new StringBuilder();
                for (Object part : parts) {
                    if (part instanceof String s) sb.append(s);
                    else {
                        Object[] pair = (Object[]) part;
                        Object v = eval((Expr) pair[0], scope);
                        sb.append(pair[1] == null ? str(v) : format(v, (String) pair[1]));
                    }
                }
                return sb.toString();
            }
            case Lambda(List<String> params, Expr body) -> {
                Map<String,Object> captured = scope == globals ? null : scope;
                return new Function("<lambda>", params, List.of(), List.of(new Return(body, line)), captured == null ? globals : captured);
            }
        }
    }

    private void comprehend(Comp c, int level, Map<String,Object> scope, List<Object> list, Map<Object,Object> dict) {
        if (level == c.targets().size()) {
            if (c.dict()) dict.put(key(eval(c.key(), scope)), eval(c.elt(), scope));
            else list.add(eval(c.elt(), scope));
            return;
        }
        outer:
        for (Object item : iterate(eval(c.iters().get(level), scope))) {
            tick();
            assign(c.targets().get(level), item, scope, null);
            for (Expr cond : c.conds().get(level)) if (!truthy(eval(cond, scope))) continue outer;
            comprehend(c, level + 1, scope, list, dict);
        }
    }

    // ------------------------------------------------------------------ calls

    /** Calls a script value (a def, a lambda, a built-in or a bound method). */
    public Object call(Object f, List<Object> args, Map<String,Object> kwargs) {
        tick();
        if (f instanceof Builtin b) return b.call(args, kwargs);
        if (f instanceof Bound(Object self, String name)) return method(self, name, args, kwargs);
        if (f instanceof Function fn) {
            Map<String,Object> local = new HashMap<>();
            if (fn.globals() != globals) local.putAll(fn.globals());   // a lambda sees its enclosing function's names
            int n = fn.params().size(), firstDefault = n - fn.defaults().size();
            if (args.size() > n) throw new IllegalArgumentException(fn.name() + "() takes " + n + " arguments but " + args.size() + " were given");
            for (int i = 0; i < n; i++) {
                String p = fn.params().get(i);
                if (i < args.size()) {
                    if (kwargs.containsKey(p)) throw new IllegalArgumentException(fn.name() + "() got multiple values for '" + p + "'");
                    local.put(p, args.get(i));
                } else if (kwargs.containsKey(p)) local.put(p, kwargs.get(p));
                else if (i >= firstDefault) local.put(p, ((Const) fn.defaults().get(i - firstDefault)).value());
                else throw new IllegalArgumentException(fn.name() + "() missing argument '" + p + "'");
            }
            if (!kwargs.isEmpty()) for (String k : kwargs.keySet()) if (!fn.params().contains(k)) throw new IllegalArgumentException(fn.name() + "() got an unexpected keyword argument '" + k + "'");
            return invoke(fn, local);
        }
        throw new IllegalArgumentException("'" + type(f) + "' object is not callable");
    }

    private Object invoke(Function fn, Map<String,Object> local) {
        if (depth >= 200) throw new IllegalArgumentException("recursion too deep (more than 200 calls)");
        depth++;
        try {
            var body = fn.body();
            Set<String> names = new HashSet<>();
            // A final return needs no exception to unwind a loop or conditional.
            int last = body.size() - 1;
            if (last >= 0 && body.get(last) instanceof Return(Expr value, int ln)) {
                for (int i = 0; i < last; i++) execOne(body.get(i), local, names);
                tick();
                line = ln;
                return value == null ? null : eval(value, local);
            }
            exec(body, local, names);
            return null;
        } catch (ReturnSignal r) {
            return r.value;
        } finally {
            depth--;
        }
    }

    private Object attribute(Object o, String name) {
        if (o instanceof PyObject p) return p.attribute(name);
        if (o instanceof List<?> || o instanceof Map<?,?> || o instanceof String || o instanceof Tuple) return new Bound(o, name);
        if (o instanceof Double d) {
            if (name.equals("is_integer")) return (Builtin) (a, k) -> d == Math.rint(d);
            if (name.equals("real")) return d;
        }
        throw new IllegalArgumentException("'" + type(o) + "' object has no attribute '" + name + "'");
    }

    @SuppressWarnings("unchecked")
    private Object method(Object self, String name, List<Object> a, Map<String,Object> kw) {
        if (self instanceof Tuple t) {
            return switch (name) {
                case "index" -> (long) indexOf(t.items(), a.getFirst());
                case "count" -> (long) t.items().stream().filter(x -> equal(x, a.getFirst())).count();
                default -> throw new IllegalArgumentException("'tuple' object has no attribute '" + name + "'");
            };
        }
        if (self instanceof List<?> raw) {
            List<Object> l = (List<Object>) raw;
            switch (name) {
                case "append" -> { l.add(arg(a, 0, name)); limit(l.size()); return null; }
                case "extend" -> { for (Object o : iterate(arg(a, 0, name))) l.add(o); limit(l.size()); return null; }
                case "insert" -> { l.add(Math.clamp(asLong(arg(a, 0, name)) < 0 ? l.size() + asLong(a.get(0)) : asLong(a.get(0)), 0, l.size()), arg(a, 1, name)); return null; }
                case "pop" -> { if (l.isEmpty()) throw new IllegalArgumentException("pop from empty list"); return l.remove(a.isEmpty() ? l.size() - 1 : listIndex(l, a.getFirst())); }
                case "remove" -> { int i = indexOf(l, arg(a, 0, name)); l.remove(i); return null; }
                case "index" -> { return (long) indexOf(l, arg(a, 0, name)); }
                case "count" -> { return (long) l.stream().filter(x -> equal(x, a.getFirst())).count(); }
                case "reverse" -> { Collections.reverse(l); return null; }
                case "clear" -> { l.clear(); return null; }
                case "copy" -> { return new ArrayList<>(l); }
                case "sort" -> { sortList(l, kw.get("key"), truthy(kw.getOrDefault("reverse", false))); return null; }
                default -> throw new IllegalArgumentException("'list' object has no attribute '" + name + "'");
            }
        }
        if (self instanceof Map<?,?> raw) {
            Map<Object,Object> m = (Map<Object,Object>) raw;
            return switch (name) {
                case "get" -> {
                    Object k = key(arg(a, 0, name));
                    Object v = m.get(k);
                    yield (v != null || m.containsKey(k)) ? v : (a.size() > 1 ? a.get(1) : null);
                }
                case "keys" -> new ArrayList<>(m.keySet());
                case "values" -> new ArrayList<>(m.values());
                case "items" -> {
                    List<Object> out = new ArrayList<>(m.size());
                    m.forEach((k, v) -> out.add(Tuple.of(k, v)));
                    yield out;
                }
                case "pop" -> { Object k = key(arg(a, 0, name)); if (!m.containsKey(k) && a.size() < 2) throw new IllegalArgumentException("key " + repr(k) + " not found"); yield m.containsKey(k) ? m.remove(k) : a.get(1); }
                case "setdefault" -> { Object k = key(arg(a, 0, name)); if (!m.containsKey(k)) m.put(k, a.size() > 1 ? a.get(1) : null); yield m.get(k); }
                case "update" -> { m.putAll((Map<Object,Object>) arg(a, 0, name)); yield null; }
                case "clear" -> { m.clear(); yield null; }
                case "copy" -> new LinkedHashMap<>(m);
                default -> throw new IllegalArgumentException("'dict' object has no attribute '" + name + "'");
            };
        }
        if (self instanceof String s) {
            return switch (name) {
                case "split" -> {
                    List<Object> out = new ArrayList<>();
                    if (a.isEmpty() || a.getFirst() == null) { for (String p : s.trim().split("\\s+")) if (!p.isEmpty()) out.add(p); }
                    else for (String p : s.split(java.util.regex.Pattern.quote(str(a.getFirst())), -1)) out.add(p);
                    yield out;
                }
                case "join" -> { StringJoiner j = new StringJoiner(s); for (Object o : iterate(arg(a, 0, name))) j.add(str(o)); yield j.toString(); }
                case "strip" -> a.isEmpty() ? s.strip() : s.replaceAll("^[" + java.util.regex.Pattern.quote(str(a.get(0))) + "]+|[" + java.util.regex.Pattern.quote(str(a.get(0))) + "]+$", "");
                case "lstrip" -> s.stripLeading();
                case "rstrip" -> s.stripTrailing();
                case "upper" -> s.toUpperCase(Locale.ROOT);
                case "lower" -> s.toLowerCase(Locale.ROOT);
                case "replace" -> s.replace(str(arg(a, 0, name)), str(arg(a, 1, name)));
                case "startswith" -> s.startsWith(str(arg(a, 0, name)));
                case "endswith" -> s.endsWith(str(arg(a, 0, name)));
                case "find" -> (long) s.indexOf(str(arg(a, 0, name)));
                case "count" -> (long) (s.isEmpty() ? 0 : s.split(java.util.regex.Pattern.quote(str(arg(a, 0, name))), -1).length - 1);
                case "format" -> { String out = s; for (Object o : a) out = out.replaceFirst("\\{\\}", java.util.regex.Matcher.quoteReplacement(str(o))); yield out; }
                case "isdigit" -> !s.isEmpty() && s.chars().allMatch(Character::isDigit);
                default -> throw new IllegalArgumentException("'str' object has no attribute '" + name + "'");
            };
        }
        throw new IllegalArgumentException("'" + type(self) + "' object has no attribute '" + name + "'");
    }

    private void sortList(List<Object> l, Object keyFn, boolean reverse) {
        List<Object> keys = new ArrayList<>(l.size());
        for (Object o : l) keys.add(keyFn == null ? o : call(keyFn, Collections.singletonList(o), Map.of()));
        Integer[] order = new Integer[l.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (x, y) -> cmp(keys.get(x), keys.get(y)));
        List<Object> sorted = new ArrayList<>(l.size());
        for (Integer i : order) sorted.add(l.get(i));
        if (reverse) Collections.reverse(sorted);
        l.clear();
        l.addAll(sorted);
    }

    private static Object arg(List<Object> a, int i, String fn) {
        if (i >= a.size()) throw new IllegalArgumentException(fn + "() is missing an argument");
        return a.get(i);
    }

    private static int indexOf(List<?> l, Object x) {
        for (int i = 0; i < l.size(); i++) if (equal(l.get(i), x)) return i;
        throw new IllegalArgumentException(repr(x) + " is not in list");
    }

    private static void limit(int size) {
        if (size > 4_000_000) throw new IllegalArgumentException("list too long (over 4 million items)");
    }

    // ------------------------------------------------------------------ values

    public static String type(Object o) {
        return switch (o) {
            case null -> "NoneType";
            case Boolean b -> "bool";
            case Long l -> "int";
            case Double d -> "float";
            case String s -> "str";
            case Tuple t -> "tuple";
            case List<?> l -> "list";
            case Map<?,?> m -> "dict";
            case Function f -> "function";
            case Builtin b -> "builtin_function";
            case Bound b -> "method";
            case PyObject p -> p.typeName();
            default -> o.getClass().getSimpleName();
        };
    }

    public static boolean truthy(Object o) {
        return switch (o) {
            case null -> false;
            case Boolean b -> b;
            case Long l -> l != 0;
            case Double d -> d != 0;
            case String s -> !s.isEmpty();
            case Tuple t -> !t.items().isEmpty();
            case Collection<?> c -> !c.isEmpty();
            case Map<?,?> m -> !m.isEmpty();
            default -> true;
        };
    }

    /** A number as a double (bools count as 0 and 1). */
    public static double num(Object o) {
        if (o instanceof Long l) return l;
        if (o instanceof Double d) return d;
        if (o instanceof Boolean b) return b ? 1 : 0;
        if (o instanceof Integer i) return i;
        throw new IllegalArgumentException("expected a number, got " + type(o) + (o instanceof String s ? " '" + s + "'" : ""));
    }

    public static long asLong(Object o) {
        if (o instanceof Long l) return l;
        if (o instanceof Boolean b) return b ? 1 : 0;
        if (o instanceof Double d) {
            if (d != Math.rint(d)) throw new IllegalArgumentException("expected a whole number, got " + d);
            return d.longValue();
        }
        throw new IllegalArgumentException("expected an int, got " + type(o));
    }

    private static boolean isInt(Object o) { return o instanceof Long || o instanceof Boolean; }

    /** Dict keys: whole floats are the same key as ints, as in Python. */
    private static Object key(Object o) {
        if (o instanceof Long || o instanceof Tuple || o instanceof String) return o;
        if (o instanceof Double d && d == Math.rint(d) && !Double.isInfinite(d)) return d.longValue();
        if (o instanceof Boolean b) return b ? 1L : 0L;
        if (o instanceof List<?>) throw new IllegalArgumentException("unhashable type: 'list'");
        return o;
    }

    private Object binary(String op, Object a, Object b) {
        if (a instanceof Long l1 && b instanceof Long l2) {
            long x = l1, y = l2;
            switch (op) {
                case "+": return boxed(Math.addExact(x, y));
                case "-": return boxed(Math.subtractExact(x, y));
                case "*": return boxed(Math.multiplyExact(x, y));
                case "//": if (y == 0) throw new IllegalArgumentException("integer division by zero"); return boxed(Math.floorDiv(x, y));
                case "%": if (y == 0) throw new IllegalArgumentException("integer modulo by zero"); return boxed(Math.floorMod(x, y));
                case "**": if (y >= 0) { double r = Math.pow(x, y); if (Math.abs(r) < 9e18) return boxed((long) r); return r; } return Math.pow(x, y);
                case "&": return boxed(x & y);
                case "|": return boxed(x | y);
                case "^": return boxed(x ^ y);
                case "<<": return boxed(x << Math.clamp(y, 0, 63));
                case ">>": return boxed(x >> Math.clamp(y, 0, 63));
                default: break;
            }
        }
        if (op.equals("+")) {
            if (a instanceof String s && b instanceof String t) { limit(s.length() + t.length()); return s + t; }
            if (a instanceof Tuple x && b instanceof Tuple y) {
                Object[] out = Arrays.copyOf(x.data, x.data.length + y.data.length);
                System.arraycopy(y.data, 0, out, x.data.length, y.data.length);
                return Tuple.ofTrusted(out);
            }
            if (a instanceof List<?> x && b instanceof List<?> y && !(a instanceof Tuple) && !(b instanceof Tuple)) {
                List<Object> out = new ArrayList<>(x); out.addAll(y); limit(out.size()); return out;
            }
        }
        if (op.equals("*")) {
            if (a instanceof String s && isInt(b)) return repeatString(s, asLong(b));
            if (b instanceof String s && isInt(a)) return repeatString(s, asLong(a));
            if (a instanceof List<?> l && !(a instanceof Tuple) && isInt(b)) return repeatList(l, asLong(b));
            if (b instanceof List<?> l && !(b instanceof Tuple) && isInt(a)) return repeatList(l, asLong(a));
        }
        if (op.equals("%") && a instanceof String s) {
            List<Object> values = b instanceof Tuple t ? t.items() : Collections.singletonList(b);
            StringBuilder out = new StringBuilder();
            int vi = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '%' && i + 1 < s.length()) {
                    int j = i + 1;
                    while (j < s.length() && "0123456789.-+".indexOf(s.charAt(j)) >= 0) j++;
                    char conv = j < s.length() ? s.charAt(j) : 's';
                    if (conv == '%') { out.append('%'); i = j; continue; }
                    if (vi >= values.size()) throw new IllegalArgumentException("not enough arguments for format string");
                    Object v = values.get(vi++);
                    String spec = s.substring(i + 1, j);
                    out.append(switch (conv) {
                        case 'd', 'i' -> String.format(Locale.ROOT, "%" + spec + "d", (long) Math.floor(num(v)));
                        case 'f', 'e', 'g' -> String.format(Locale.ROOT, "%" + spec + conv, num(v));
                        case 'r' -> repr(v);
                        default -> str(v);
                    });
                    i = j;
                } else out.append(c);
            }
            return out.toString();
        }
        if (isInt(a) && isInt(b)) {
            long x = asLong(a), y = asLong(b);
            switch (op) {
                case "+": return Math.addExact(x, y);
                case "-": return Math.subtractExact(x, y);
                case "*": return Math.multiplyExact(x, y);
                case "//": if (y == 0) throw new IllegalArgumentException("integer division by zero"); return Math.floorDiv(x, y);
                case "%": if (y == 0) throw new IllegalArgumentException("integer modulo by zero"); return Math.floorMod(x, y);
                case "**": if (y >= 0) { double r = Math.pow(x, y); if (Math.abs(r) < 9e18) return (long) r; return r; } return Math.pow(x, y);
                case "&": return x & y;
                case "|": return x | y;
                case "^": return x ^ y;
                case "<<": return x << Math.clamp(y, 0, 63);
                case ">>": return x >> Math.clamp(y, 0, 63);
                default: break;
            }
        }
        double x = num(a), y = num(b);
        return switch (op) {
            case "+" -> x + y;
            case "-" -> x - y;
            case "*" -> x * y;
            case "/" -> { if (y == 0) throw new IllegalArgumentException("division by zero"); yield x / y; }
            case "//" -> { if (y == 0) throw new IllegalArgumentException("division by zero"); yield Math.floor(x / y); }
            case "%" -> { if (y == 0) throw new IllegalArgumentException("modulo by zero"); double m = x % y; yield m != 0 && (m < 0) != (y < 0) ? m + y : m; }
            case "**" -> Math.pow(x, y);
            default -> throw new IllegalArgumentException("unsupported operand types for " + op + ": '" + type(a) + "' and '" + type(b) + "'");
        };
    }

    private static String repeatString(String s, long n) {
        if (n <= 0) return "";
        limit((int) Math.min(Integer.MAX_VALUE, s.length() * n));
        return s.repeat((int) n);
    }

    private static List<Object> repeatList(List<?> l, long n) {
        List<Object> out = new ArrayList<>();
        limit((int) Math.min(Integer.MAX_VALUE, l.size() * Math.max(0, n)));
        for (long i = 0; i < n; i++) out.addAll(l);
        return out;
    }

    private boolean compare(String op, Object a, Object b) {
        if (a instanceof Long l1 && b instanceof Long l2) {
            long x = l1, y = l2;
            switch (op) {
                case "==": return x == y;
                case "!=": return x != y;
                case "<": return x < y;
                case "<=": return x <= y;
                case ">": return x > y;
                case ">=": return x >= y;
                default: break;
            }
        }
        return switch (op) {
            case "==" -> equal(a, b);
            case "!=" -> !equal(a, b);
            case "<" -> cmp(a, b) < 0;
            case "<=" -> cmp(a, b) <= 0;
            case ">" -> cmp(a, b) > 0;
            case ">=" -> cmp(a, b) >= 0;
            case "in" -> contains(b, a);
            case "not in" -> !contains(b, a);
            case "is" -> a == b || (a == null && b == null) || (a instanceof Boolean && a.equals(b));
            case "is not" -> !(a == b || (a == null && b == null) || (a instanceof Boolean && a.equals(b)));
            default -> throw new IllegalArgumentException("bad comparison " + op);
        };
    }

    private boolean contains(Object container, Object x) {
        if (container instanceof Map<?,?> m) return m.containsKey(key(x));
        if (container instanceof String s) return s.contains(str(x));
        if (container instanceof Tuple t) {
            Object[] d = t.data;
            for (int i = 0; i < d.length; i++) if (equal(d[i], x)) return true;
            return false;
        }
        if (container instanceof List<?> l) {
            for (int i = 0, sz = l.size(); i < sz; i++) if (equal(l.get(i), x)) return true;
            return false;
        }
        if (container instanceof PyObject p && p.attribute("__contains__") instanceof Builtin b) return truthy(b.call(Collections.singletonList(x), Map.of()));
        throw new IllegalArgumentException("argument of type '" + type(container) + "' is not iterable");
    }

    public static boolean equal(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof Long l1 && b instanceof Long l2) return l1.longValue() == l2.longValue();
        if (a instanceof String s1 && b instanceof String s2) return s1.equals(s2);
        if ((a instanceof Long || a instanceof Double || a instanceof Boolean) && (b instanceof Long || b instanceof Double || b instanceof Boolean))
            return num(a) == num(b);
        if (a instanceof Tuple x && b instanceof Tuple y) return x.equals(y);
        if (a instanceof List<?> x && b instanceof List<?> y && !(a instanceof Tuple) && !(b instanceof Tuple)) return seqEqual(x, y);
        return a.equals(b);
    }

    private static boolean seqEqual(List<?> x, List<?> y) {
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) if (!equal(x.get(i), y.get(i))) return false;
        return true;
    }

    static int cmp(Object a, Object b) {
        if ((a instanceof Long || a instanceof Double || a instanceof Boolean) && (b instanceof Long || b instanceof Double || b instanceof Boolean))
            return Double.compare(num(a), num(b));
        if (a instanceof String x && b instanceof String y) return x.compareTo(y);
        List<?> x = a instanceof Tuple t ? t.items() : a instanceof List<?> l ? l : null;
        List<?> y = b instanceof Tuple t ? t.items() : b instanceof List<?> l ? l : null;
        if (x != null && y != null) {
            for (int i = 0; i < Math.min(x.size(), y.size()); i++) { int c = cmp(x.get(i), y.get(i)); if (c != 0) return c; }
            return Integer.compare(x.size(), y.size());
        }
        throw new IllegalArgumentException("cannot compare '" + type(a) + "' and '" + type(b) + "'");
    }

    /** What a for loop walks over. */
    public Iterable<Object> iterate(Object o) {
        if (o instanceof Tuple t) return t.items();
        if (o instanceof List<?> l) { @SuppressWarnings("unchecked") List<Object> copy = (List<Object>) l; return new ArrayList<>(copy); }
        if (o instanceof Map<?,?> m) return new ArrayList<>(m.keySet());
        if (o instanceof String s) { List<Object> out = new ArrayList<>(); for (char c : s.toCharArray()) out.add(String.valueOf(c)); return out; }
        if (o instanceof Range r) return r;
        if (o instanceof PyObject p && p.attribute("__iter__") instanceof Builtin b) return iterate(b.call(List.of(), Map.of()));
        throw new IllegalArgumentException("'" + type(o) + "' object is not iterable");
    }

    /** range() without making a list. */
    public record Range(long start, long stop, long step) implements Iterable<Object>, PyObject {
        public long size() { return step > 0 ? Math.max(0, (stop - start + step - 1) / step) : Math.max(0, (start - stop - step - 1) / -step); }
        @Override public Iterator<Object> iterator() {
            return new Iterator<>() {
                long next = start;
                @Override public boolean hasNext() { return step > 0 ? next < stop : next > stop; }
                @Override public Object next() { long v = next; next += step; return v; }
            };
        }
        @Override public Object attribute(String name) { throw new IllegalArgumentException("'range' object has no attribute '" + name + "'"); }
        @Override public String typeName() { return "range"; }
    }

    private static int listIndex(List<?> l, Object i) {
        long k = asLong(i);
        if (k < 0) k += l.size();
        if (k < 0 || k >= l.size()) throw new IllegalArgumentException("index " + i + " out of range (size " + l.size() + ")");
        return (int) k;
    }

    private Object item(Object o, Object i) {
        if (o instanceof Map<?,?> m) {
            Object k = key(i);
            if (!m.containsKey(k)) throw new IllegalArgumentException("key " + repr(i) + " not found");
            return m.get(k);
        }
        if (o instanceof Tuple t) return t.items().get(listIndex(t.items(), i));
        if (o instanceof List<?> l) return l.get(listIndex(l, i));
        if (o instanceof String s) { int k = (int) asLong(i); if (k < 0) k += s.length(); if (k < 0 || k >= s.length()) throw new IllegalArgumentException("string index out of range"); return String.valueOf(s.charAt(k)); }
        if (o instanceof Range r) { long k = asLong(i); if (k < 0) k += r.size(); if (k < 0 || k >= r.size()) throw new IllegalArgumentException("range index out of range"); return r.start() + k * r.step(); }
        if (o instanceof PyObject p && p.attribute("__getitem__") instanceof Builtin b) return b.call(Collections.singletonList(i), Map.of());
        throw new IllegalArgumentException("'" + type(o) + "' object is not subscriptable");
    }

    private Object slice(Object o, Object lo, Object hi, Object stepObj) {
        List<Object> items;
        if (o instanceof String) items = null;
        else if (o instanceof Tuple t) items = t.items();
        else if (o instanceof List<?> l) { @SuppressWarnings("unchecked") List<Object> x = (List<Object>) l; items = x; }
        else throw new IllegalArgumentException("'" + type(o) + "' cannot be sliced");
        int n = o instanceof String s ? s.length() : items.size();
        long step = stepObj == null ? 1 : asLong(stepObj);
        if (step == 0) throw new IllegalArgumentException("slice step cannot be zero");
        long start = lo == null ? (step > 0 ? 0 : n - 1) : asLong(lo), stop = hi == null ? (step > 0 ? n : -n - 1) : asLong(hi);
        if (start < 0) start += n;
        if (stop < 0) stop += n;
        start = step > 0 ? Math.clamp(start, 0, n) : Math.clamp(start, -1, n - 1);
        stop = step > 0 ? Math.clamp(stop, 0, n) : Math.clamp(stop, -1, n - 1);
        if (o instanceof String s) {
            if (step == 1) return start >= stop ? "" : s.substring((int) start, (int) stop);
            var sb = new StringBuilder();
            for (long i = start; step > 0 ? i < stop : i > stop; i += step) sb.append(s.charAt((int) i));
            return sb.toString();
        }
        List<Object> out = new ArrayList<>();
        for (long i = start; step > 0 ? i < stop : i > stop; i += step) out.add(items.get((int) i));
        if (o instanceof Tuple) return new Tuple(out);
        return out;
    }

    public static String str(Object o) {
        if (o instanceof String s) return s;
        return repr(o);
    }

    public static String repr(Object o) {
        return switch (o) {
            case null -> "None";
            case Boolean b -> b ? "True" : "False";
            case Long l -> Long.toString(l);
            case Double d -> d.isInfinite() ? (d > 0 ? "inf" : "-inf") : d.isNaN() ? "nan"
                    : d == Math.rint(d) && Math.abs(d) < 1e16 ? String.format(Locale.ROOT, "%.1f", d) : Double.toString(d);
            case String s -> "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
            case Tuple t -> t.items().size() == 1 ? "(" + repr(t.items().getFirst()) + ",)" : "(" + join(t.items()) + ")";
            case List<?> l -> "[" + join(l) + "]";
            case Map<?,?> m -> {
                StringJoiner j = new StringJoiner(", ", "{", "}");
                m.forEach((k, v) -> j.add(repr(k) + ": " + repr(v)));
                yield j.toString();
            }
            case Range r -> "range(" + r.start() + ", " + r.stop() + (r.step() == 1 ? "" : ", " + r.step()) + ")";
            case Function f -> "<function " + f.name() + ">";
            case PyObject p -> "<" + p.typeName() + ">";
            default -> "<" + type(o) + ">";
        };
    }

    private static String join(List<?> items) {
        StringJoiner j = new StringJoiner(", ");
        for (int i = 0; i < Math.min(items.size(), 1000); i++) j.add(repr(items.get(i)));
        if (items.size() > 1000) j.add("...");
        return j.toString();
    }

    private static String format(Object v, String spec) {
        if (spec.isEmpty()) return str(v);
        char conv = spec.charAt(spec.length() - 1);
        String body = spec.substring(0, spec.length() - 1);
        if (conv == 'd') return String.format(Locale.ROOT, "%" + body + "d", (long) Math.floor(num(v)));
        if (conv == 'f' || conv == 'e' || conv == 'g') return String.format(Locale.ROOT, "%" + body + conv, num(v));
        if (conv == '%') return String.format(Locale.ROOT, "%" + body + "f%%", num(v) * 100);
        if (Character.isDigit(conv)) return String.format(Locale.ROOT, "%" + (spec.startsWith("<") ? "-" + spec.substring(1) : spec.replace(">", "")) + "s", str(v));
        return str(v);
    }

    // ------------------------------------------------------------------ built-ins

    private static double number(List<Object> a, int i, String fn) { return num(arg(a, i, fn)); }

    private static Builtin math1(java.util.function.DoubleUnaryOperator f, String name) {
        return (a, k) -> f.applyAsDouble(number(a, 0, name));
    }

    private void installBuiltins() {
        Map<String,Object> b = builtins;
        b.put("print", (Builtin) (a, k) -> {
            StringJoiner j = new StringJoiner(k.containsKey("sep") ? str(k.get("sep")) : " ");
            for (Object o : a) j.add(str(o));
            if (printed.length() < 20_000) printed.append(j).append(k.containsKey("end") ? str(k.get("end")) : "\n");
            return null;
        });
        b.put("range", (Builtin) (a, k) -> {
            long start = 0, stop, step = 1;
            if (a.size() == 1) stop = asLong(a.get(0));
            else { start = asLong(arg(a, 0, "range")); stop = asLong(arg(a, 1, "range")); if (a.size() > 2) step = asLong(a.get(2)); }
            if (step == 0) throw new IllegalArgumentException("range() step must not be zero");
            return new Range(start, stop, step);
        });
        b.put("len", (Builtin) (a, k) -> {
            Object o = arg(a, 0, "len");
            return switch (o) {
                case String s -> (long) s.length();
                case Tuple t -> (long) t.items().size();
                case Collection<?> c -> (long) c.size();
                case Map<?,?> m -> (long) m.size();
                case Range r -> r.size();
                case PyObject p when p.attribute("__len__") instanceof Builtin f -> f.call(List.of(), Map.of());
                default -> throw new IllegalArgumentException("object of type '" + type(o) + "' has no len()");
            };
        });
        b.put("int", (Builtin) (a, k) -> {
            if (a.isEmpty()) return 0L;
            Object o = a.getFirst();
            if (o instanceof String s) {
                try { return Long.parseLong(s.trim(), a.size() > 1 ? (int) asLong(a.get(1)) : 10); }
                catch (NumberFormatException e) { throw new IllegalArgumentException("invalid literal for int(): '" + s + "'"); }
            }
            double d = num(o);
            if (!Double.isFinite(d)) throw new IllegalArgumentException("cannot convert " + repr(o) + " to int");
            return (long) d;
        });
        b.put("float", (Builtin) (a, k) -> {
            if (a.isEmpty()) return 0.0;
            if (a.getFirst() instanceof String s) {
                try { return switch (s.trim().toLowerCase(Locale.ROOT)) { case "inf" -> Double.POSITIVE_INFINITY; case "-inf" -> Double.NEGATIVE_INFINITY; case "nan" -> Double.NaN; default -> Double.parseDouble(s.trim()); }; }
                catch (NumberFormatException e) { throw new IllegalArgumentException("could not convert string to float: '" + s + "'"); }
            }
            return num(a.getFirst());
        });
        b.put("str", (Builtin) (a, k) -> a.isEmpty() ? "" : str(a.getFirst()));
        b.put("repr", (Builtin) (a, k) -> repr(arg(a, 0, "repr")));
        b.put("bool", (Builtin) (a, k) -> !a.isEmpty() && truthy(a.getFirst()));
        b.put("list", (Builtin) (a, k) -> { List<Object> out = new ArrayList<>(); if (!a.isEmpty()) for (Object o : iterate(a.getFirst())) out.add(o); limit(out.size()); return out; });
        b.put("tuple", (Builtin) (a, k) -> { List<Object> out = new ArrayList<>(); if (!a.isEmpty()) for (Object o : iterate(a.getFirst())) out.add(o); return new Tuple(out); });
        b.put("dict", (Builtin) (a, k) -> {
            Map<Object,Object> out = new LinkedHashMap<>();
            if (!a.isEmpty()) {
                if (a.getFirst() instanceof Map<?,?> m) m.forEach((x, y) -> out.put(x, y));
                else for (Object pair : iterate(a.getFirst())) { List<Object> p = new ArrayList<>(); for (Object o : iterate(pair)) p.add(o); out.put(key(p.get(0)), p.get(1)); }
            }
            k.forEach(out::put);
            return out;
        });
        b.put("set", (Builtin) (a, k) -> {             // a set is a list without duplicates here
            List<Object> out = new ArrayList<>();
            if (!a.isEmpty()) for (Object o : iterate(a.getFirst())) if (out.stream().noneMatch(x -> equal(x, o))) out.add(o);
            return out;
        });
        b.put("abs", (Builtin) (a, k) -> { Object o = arg(a, 0, "abs"); return o instanceof Long l ? (Object) Math.abs(l) : (Object) Math.abs(num(o)); });
        b.put("min", (Builtin) (a, k) -> extreme(a, k, -1));
        b.put("max", (Builtin) (a, k) -> extreme(a, k, 1));
        b.put("sum", (Builtin) (a, k) -> {
            Object total = a.size() > 1 ? a.get(1) : 0L;
            for (Object o : iterate(arg(a, 0, "sum"))) total = binary("+", total, o);
            return total;
        });
        b.put("round", (Builtin) (a, k) -> {
            double v = number(a, 0, "round");
            if (a.size() < 2 || a.get(1) == null) return (long) Math.rint(v);
            double scale = Math.pow(10, asLong(a.get(1)));
            return Math.rint(v * scale) / scale;
        });
        b.put("divmod", (Builtin) (a, k) -> new Tuple(List.of(binary("//", arg(a, 0, "divmod"), arg(a, 1, "divmod")), binary("%", a.get(0), a.get(1)))));
        b.put("pow", (Builtin) (a, k) -> binary("**", arg(a, 0, "pow"), arg(a, 1, "pow")));
        b.put("sorted", (Builtin) (a, k) -> {
            List<Object> out = new ArrayList<>();
            for (Object o : iterate(arg(a, 0, "sorted"))) out.add(o);
            sortList(out, k.get("key"), truthy(k.getOrDefault("reverse", false)));
            return out;
        });
        b.put("reversed", (Builtin) (a, k) -> { List<Object> out = new ArrayList<>(); for (Object o : iterate(arg(a, 0, "reversed"))) out.add(o); Collections.reverse(out); return out; });
        b.put("enumerate", (Builtin) (a, k) -> {
            List<Object> out = new ArrayList<>();
            long i = a.size() > 1 ? asLong(a.get(1)) : k.containsKey("start") ? asLong(k.get("start")) : 0;
            for (Object o : iterate(arg(a, 0, "enumerate"))) { tick(); out.add(new Tuple(Arrays.asList(i++, o))); }
            return out;
        });
        b.put("zip", (Builtin) (a, k) -> {
            List<List<Object>> lists = new ArrayList<>();
            for (Object o : a) { List<Object> l = new ArrayList<>(); for (Object x : iterate(o)) l.add(x); lists.add(l); }
            int n = lists.stream().mapToInt(List::size).min().orElse(0);
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < n; i++) { List<Object> row = new ArrayList<>(); for (List<Object> l : lists) row.add(l.get(i)); out.add(new Tuple(row)); }
            return out;
        });
        b.put("any", (Builtin) (a, k) -> { for (Object o : iterate(arg(a, 0, "any"))) if (truthy(o)) return true; return false; });
        b.put("all", (Builtin) (a, k) -> { for (Object o : iterate(arg(a, 0, "all"))) if (!truthy(o)) return false; return true; });
        b.put("map", (Builtin) (a, k) -> { List<Object> out = new ArrayList<>(); for (Object o : iterate(arg(a, 1, "map"))) out.add(call(a.get(0), Collections.singletonList(o), Map.of())); return out; });
        b.put("filter", (Builtin) (a, k) -> {
            List<Object> out = new ArrayList<>();
            for (Object o : iterate(arg(a, 1, "filter"))) if (a.get(0) == null ? truthy(o) : truthy(call(a.get(0), Collections.singletonList(o), Map.of()))) out.add(o);
            return out;
        });
        b.put("isinstance", (Builtin) (a, k) -> {
            Object v = arg(a, 0, "isinstance"), t = arg(a, 1, "isinstance");
            List<Object> types = t instanceof Tuple tu ? tu.items() : List.of(t);
            for (Object type : types) if (type instanceof Builtin bt && typeOf(bt).equals(type(v))) return true;
            return false;
        });
        b.put("type", (Builtin) (a, k) -> type(arg(a, 0, "type")));
        b.put("chr", (Builtin) (a, k) -> String.valueOf((char) asLong(arg(a, 0, "chr"))));
        b.put("ord", (Builtin) (a, k) -> (long) str(arg(a, 0, "ord")).charAt(0));
        b.put("hex", (Builtin) (a, k) -> "0x" + Long.toHexString(asLong(arg(a, 0, "hex"))));
        b.put("__fail", (Builtin) (a, k) -> { throw new IllegalArgumentException("AssertionError: " + str(a.getFirst())); });

        Module math = new Module("math");
        math.members.put("pi", Math.PI);
        math.members.put("e", Math.E);
        math.members.put("tau", Math.PI * 2);
        math.members.put("inf", Double.POSITIVE_INFINITY);
        math.members.put("sqrt", (Builtin) (a, k) -> { double v = number(a, 0, "sqrt"); if (v < 0) throw new IllegalArgumentException("math domain error"); return Math.sqrt(v); });
        math.members.put("sin", math1(Math::sin, "sin"));
        math.members.put("cos", math1(Math::cos, "cos"));
        math.members.put("tan", math1(Math::tan, "tan"));
        math.members.put("asin", math1(Math::asin, "asin"));
        math.members.put("acos", math1(Math::acos, "acos"));
        math.members.put("atan", math1(Math::atan, "atan"));
        math.members.put("atan2", (Builtin) (a, k) -> Math.atan2(number(a, 0, "atan2"), number(a, 1, "atan2")));
        math.members.put("hypot", (Builtin) (a, k) -> { double s = 0; for (Object o : a) s += num(o) * num(o); return Math.sqrt(s); });
        math.members.put("exp", math1(Math::exp, "exp"));
        math.members.put("log", (Builtin) (a, k) -> a.size() > 1 ? Math.log(number(a, 0, "log")) / Math.log(number(a, 1, "log")) : Math.log(number(a, 0, "log")));
        math.members.put("log2", math1(v -> Math.log(v) / Math.log(2), "log2"));
        math.members.put("log10", math1(Math::log10, "log10"));
        math.members.put("pow", (Builtin) (a, k) -> Math.pow(number(a, 0, "pow"), number(a, 1, "pow")));
        math.members.put("floor", (Builtin) (a, k) -> (long) Math.floor(number(a, 0, "floor")));
        math.members.put("ceil", (Builtin) (a, k) -> (long) Math.ceil(number(a, 0, "ceil")));
        math.members.put("trunc", (Builtin) (a, k) -> (long) number(a, 0, "trunc"));
        math.members.put("fabs", math1(Math::abs, "fabs"));
        math.members.put("degrees", math1(Math::toDegrees, "degrees"));
        math.members.put("radians", math1(Math::toRadians, "radians"));
        math.members.put("isclose", (Builtin) (a, k) -> Math.abs(number(a, 0, "isclose") - number(a, 1, "isclose")) <= 1e-9 * Math.max(1, Math.max(Math.abs(num(a.get(0))), Math.abs(num(a.get(1))))));
        math.members.put("dist", (Builtin) (a, k) -> {
            List<Object> p = new ArrayList<>(), q = new ArrayList<>();
            for (Object o : iterate(arg(a, 0, "dist"))) p.add(o);
            for (Object o : iterate(arg(a, 1, "dist"))) q.add(o);
            double s = 0;
            for (int i = 0; i < Math.min(p.size(), q.size()); i++) { double d = num(p.get(i)) - num(q.get(i)); s += d * d; }
            return Math.sqrt(s);
        });
        math.members.put("lerp", (Builtin) (a, k) -> { double x = number(a, 0, "lerp"), y = number(a, 1, "lerp"), t = number(a, 2, "lerp"); return x + (y - x) * t; });
        math.members.put("clamp", (Builtin) (a, k) -> Math.clamp(number(a, 0, "clamp"), number(a, 1, "clamp"), number(a, 2, "clamp")));
        modules.put("math", math);

        Module rnd = new Module("random");
        rnd.members.put("random", (Builtin) (a, k) -> random.nextDouble());
        rnd.members.put("seed", (Builtin) (a, k) -> { random.setSeed(a.isEmpty() ? 0 : (long) num(a.getFirst())); return null; });
        rnd.members.put("uniform", (Builtin) (a, k) -> { double x = number(a, 0, "uniform"), y = number(a, 1, "uniform"); return x + (y - x) * random.nextDouble(); });
        rnd.members.put("randint", (Builtin) (a, k) -> {
            long x = asLong(arg(a, 0, "randint")), y = asLong(arg(a, 1, "randint"));
            if (y < x) throw new IllegalArgumentException("empty range for randint");
            return x + (long) Math.floor(random.nextDouble() * (y - x + 1));
        });
        rnd.members.put("randrange", (Builtin) (a, k) -> {
            long x = a.size() > 1 ? asLong(a.get(0)) : 0, y = asLong(a.size() > 1 ? a.get(1) : arg(a, 0, "randrange"));
            if (y <= x) throw new IllegalArgumentException("empty range for randrange");
            return x + (long) Math.floor(random.nextDouble() * (y - x));
        });
        rnd.members.put("choice", (Builtin) (a, k) -> {
            List<Object> l = new ArrayList<>();
            for (Object o : iterate(arg(a, 0, "choice"))) l.add(o);
            if (l.isEmpty()) throw new IllegalArgumentException("cannot choose from an empty sequence");
            return l.get(random.nextInt(l.size()));
        });
        rnd.members.put("shuffle", (Builtin) (a, k) -> { @SuppressWarnings("unchecked") List<Object> l = (List<Object>) arg(a, 0, "shuffle"); Collections.shuffle(l, random); return null; });
        rnd.members.put("gauss", (Builtin) (a, k) -> number(a, 0, "gauss") + random.nextGaussian() * number(a, 1, "gauss"));
        modules.put("random", rnd);
        for (String name : List.of("int", "float", "str", "bool", "list", "tuple", "dict")) typeNames.put(builtins.get(name), name);
    }

    private final Map<Object,String> typeNames = new IdentityHashMap<>();

    private String typeOf(Builtin b) { return typeNames.getOrDefault(b, "?"); }

    /** Registers a module that {@code import} finds. */
    public Module module(String name) { return modules.computeIfAbsent(name, Module::new); }

    public void member(String module, String name, Object value) { module(module).members.put(name, value); }

    private Object extreme(List<Object> a, Map<String,Object> k, int sign) {
        List<Object> items = a;
        if (a.size() == 1) {
            items = new ArrayList<>();
            for (Object o : iterate(a.getFirst())) items.add(o);
        }
        if (items.isEmpty()) {
            if (k.containsKey("default")) return k.get("default");
            throw new IllegalArgumentException((sign > 0 ? "max" : "min") + "() arg is an empty sequence");
        }
        Object keyFn = k.get("key");
        Object best = items.getFirst(), bestKey = keyFn == null ? best : call(keyFn, Collections.singletonList(best), Map.of());
        for (int i = 1; i < items.size(); i++) {
            Object o = items.get(i), key = keyFn == null ? o : call(keyFn, Collections.singletonList(o), Map.of());
            if (cmp(key, bestKey) * sign > 0) { best = o; bestKey = key; }
        }
        return best;
    }
}
