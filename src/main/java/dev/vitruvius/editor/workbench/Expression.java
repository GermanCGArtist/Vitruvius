package dev.vitruvius.editor.workbench;

import java.util.*;
import java.util.function.ToDoubleFunction;

/**
 * A Houdini-style parameter expression, such as {@code ch("../Wall/size.y") * 2 + 1}.
 * Numbers, + - * / % ^, comparisons (1 or 0), parentheses, pi and e, and the functions
 * ch / chf (a parameter reference), min, max, abs, floor, ceil, round, trunc, sqrt, pow, clamp,
 * sin, cos, tan (degrees, like Houdini) and if(condition, then, else).
 */
public final class Expression {
    /** A ch() path literal: its text and where that text sits in the source, quotes excluded. */
    public record Reference(String path, int start, int end) {}

    private interface Node { double eval(ToDoubleFunction<String> ch); }

    public final String source;
    private final Node root;
    private final List<Reference> references = new ArrayList<>();
    private int pos;

    private Expression(String source) {
        this.source = source;
        this.root = parseAll();
    }

    /** Parses {@code source}; throws IllegalArgumentException with a readable message on a syntax error. */
    public static Expression parse(String source) {
        if (source == null || source.isBlank()) throw new IllegalArgumentException("Empty expression");
        return new Expression(source);
    }

    /** The value, with {@code ch} resolving each parameter path. */
    public double evaluate(ToDoubleFunction<String> ch) {
        double v = root.eval(ch);
        if (!Double.isFinite(v)) throw new IllegalArgumentException("Expression is not a finite number: " + source);
        return v == 0.0 ? 0.0 : v;
    }

    public List<Reference> references() { return Collections.unmodifiableList(references); }

    /** A ch() call for {@code path}, quoted so that it parses back to the same path. */
    public static String reference(String path) {
        return "ch(\"" + path.replace("\\","\\\\").replace("\"","\\\"") + "\")";
    }

    // ------------------------------------------------------------------ parser

    private Node parseAll() {
        Node n = comparison();
        skip();
        if (pos < source.length()) throw error("Unexpected '" + source.charAt(pos) + "'");
        return n;
    }

    private Node comparison() {
        Node left = sum();
        while (true) {
            String op = peekAny("<=", ">=", "==", "!=", "<", ">");
            if (op == null) return left;
            pos += op.length();
            Node a = left, b = sum();
            left = switch (op) {
                case "<=" -> ch -> a.eval(ch) <= b.eval(ch) ? 1 : 0;
                case ">=" -> ch -> a.eval(ch) >= b.eval(ch) ? 1 : 0;
                case "==" -> ch -> Math.abs(a.eval(ch) - b.eval(ch)) < 1e-9 ? 1 : 0;
                case "!=" -> ch -> Math.abs(a.eval(ch) - b.eval(ch)) >= 1e-9 ? 1 : 0;
                case "<" -> ch -> a.eval(ch) < b.eval(ch) ? 1 : 0;
                default -> ch -> a.eval(ch) > b.eval(ch) ? 1 : 0;
            };
        }
    }

    private Node sum() {
        Node left = product();
        while (true) {
            if (eat('+')) { Node a = left, b = product(); left = ch -> a.eval(ch) + b.eval(ch); }
            else if (eat('-')) { Node a = left, b = product(); left = ch -> a.eval(ch) - b.eval(ch); }
            else return left;
        }
    }

    private Node product() {
        Node left = unary();
        while (true) {
            if (eat('*')) { Node a = left, b = unary(); left = ch -> a.eval(ch) * b.eval(ch); }
            else if (eat('/')) {
                Node a = left, b = unary();
                left = ch -> {
                    double d = b.eval(ch);
                    if (d == 0) throw new IllegalArgumentException("Division by zero in expression");
                    return a.eval(ch) / d;
                };
            }
            else if (eat('%')) {
                Node a = left, b = unary();
                left = ch -> {
                    double d = b.eval(ch);
                    if (d == 0) throw new IllegalArgumentException("Modulo by zero in expression");
                    double r = a.eval(ch) % d;
                    return r != 0 && (r < 0) != (d < 0) ? r + d : r;
                };
            }
            else return left;
        }
    }

    private Node unary() {
        if (eat('-')) { Node a = unary(); return ch -> -a.eval(ch); }
        if (eat('+')) return unary();
        Node base = primary();
        if (eat('^')) { Node exp = unary(); return ch -> Math.pow(base.eval(ch), exp.eval(ch)); }
        return base;
    }

    private Node primary() {
        skip();
        if (pos >= source.length()) throw error("Expression ends too early");
        char c = source.charAt(pos);
        if (eat('(')) {
            Node inner = comparison();
            expect(')');
            return inner;
        }
        if (Character.isDigit(c) || c == '.') return number();
        if (Character.isLetter(c) || c == '_') {
            String name = identifier();
            if (!eat('(')) {
                return switch (name.toLowerCase(Locale.ROOT)) {
                    case "pi" -> ch -> Math.PI;
                    case "e" -> ch -> Math.E;
                    default -> throw error("Unknown name '" + name + "'");
                };
            }
            return call(name.toLowerCase(Locale.ROOT));
        }
        if (c == '"' || c == '\'') throw error("Quoted text only goes inside ch(\"...\")");
        throw error("Unexpected '" + c + "'");
    }

    private Node call(String name) {
        if (name.equals("ch") || name.equals("chf")) {
            skip();
            Reference ref = string();
            references.add(ref);
            expect(')');
            String path = ref.path();
            return ch -> ch.applyAsDouble(path);
        }
        List<Node> args = new ArrayList<>();
        skip();
        if (!eat(')')) {
            do args.add(comparison()); while (eat(','));
            expect(')');
        }
        Node[] a = args.toArray(Node[]::new);
        return switch (name) {
            case "min" -> { atLeast(name, a, 1); yield ch -> { double m = Double.POSITIVE_INFINITY; for (Node x : a) m = Math.min(m, x.eval(ch)); return m; }; }
            case "max" -> { atLeast(name, a, 1); yield ch -> { double m = Double.NEGATIVE_INFINITY; for (Node x : a) m = Math.max(m, x.eval(ch)); return m; }; }
            case "abs" -> one(name, a, Math::abs);
            case "floor" -> one(name, a, Math::floor);
            case "ceil" -> one(name, a, Math::ceil);
            case "round" -> one(name, a, v -> (double)Math.round(v));
            case "trunc", "int" -> one(name, a, v -> v < 0 ? Math.ceil(v) : Math.floor(v));
            case "sqrt" -> one(name, a, v -> {
                if (v < 0) throw new IllegalArgumentException("sqrt of a negative number");
                return Math.sqrt(v);
            });
            case "sin" -> one(name, a, v -> Math.sin(Math.toRadians(v)));
            case "cos" -> one(name, a, v -> Math.cos(Math.toRadians(v)));
            case "tan" -> one(name, a, v -> Math.tan(Math.toRadians(v)));
            case "pow" -> { exactly(name, a, 2); yield ch -> Math.pow(a[0].eval(ch), a[1].eval(ch)); }
            case "clamp" -> { exactly(name, a, 3); yield ch -> Math.clamp(a[0].eval(ch), a[1].eval(ch), Math.max(a[1].eval(ch), a[2].eval(ch))); }
            case "if" -> { exactly(name, a, 3); yield ch -> a[0].eval(ch) != 0 ? a[1].eval(ch) : a[2].eval(ch); }
            default -> throw error("Unknown function '" + name + "'");
        };
    }

    private Node one(String name, Node[] a, java.util.function.DoubleUnaryOperator f) {
        exactly(name, a, 1);
        Node x = a[0];
        return ch -> f.applyAsDouble(x.eval(ch));
    }
    private void exactly(String name, Node[] a, int n) {
        if (a.length != n) throw error(name + "() takes " + n + (n == 1 ? " value" : " values"));
    }
    private void atLeast(String name, Node[] a, int n) {
        if (a.length < n) throw error(name + "() needs at least " + n + " value");
    }

    private Node number() {
        int start = pos;
        while (pos < source.length() && (Character.isDigit(source.charAt(pos)) || source.charAt(pos) == '.')) pos++;
        if (pos < source.length() && (source.charAt(pos) == 'e' || source.charAt(pos) == 'E')) {
            int save = pos++;
            if (pos < source.length() && (source.charAt(pos) == '+' || source.charAt(pos) == '-')) pos++;
            if (pos < source.length() && Character.isDigit(source.charAt(pos))) {
                while (pos < source.length() && Character.isDigit(source.charAt(pos))) pos++;
            } else pos = save;
        }
        try {
            double v = Double.parseDouble(source.substring(start, pos));
            return ch -> v;
        } catch (NumberFormatException e) {
            pos = start;
            throw error("Bad number");
        }
    }

    private String identifier() {
        int start = pos;
        while (pos < source.length() && (Character.isLetterOrDigit(source.charAt(pos)) || source.charAt(pos) == '_')) pos++;
        return source.substring(start, pos);
    }

    private Reference string() {
        if (pos >= source.length() || (source.charAt(pos) != '"' && source.charAt(pos) != '\''))
            throw error("ch() takes a quoted path, like ch(\"../Box/size.y\")");
        char quote = source.charAt(pos++);
        int start = pos;
        StringBuilder text = new StringBuilder();
        while (pos < source.length() && source.charAt(pos) != quote) {
            char c = source.charAt(pos++);
            if (c == '\\' && pos < source.length()) c = source.charAt(pos++);
            text.append(c);
        }
        if (pos >= source.length()) throw error("Missing closing quote");
        int end = pos++;
        return new Reference(text.toString(), start, end);
    }

    private void skip() { while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) pos++; }
    private boolean eat(char c) {
        skip();
        if (pos < source.length() && source.charAt(pos) == c) { pos++; return true; }
        return false;
    }
    private String peekAny(String... ops) {
        skip();
        for (String op : ops) if (source.startsWith(op, pos)) return op;
        return null;
    }
    private void expect(char c) { if (!eat(c)) throw error("Expected '" + c + "'"); }
    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message + " at position " + (pos + 1) + " in: " + source);
    }
}
