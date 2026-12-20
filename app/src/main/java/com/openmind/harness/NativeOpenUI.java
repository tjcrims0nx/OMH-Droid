package com.openmind.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** A bounded, non-executable subset of OpenUI Lang, shared in shape with the Apple port. */
final class NativeOpenUI {
    private NativeOpenUI() {}
    enum Style { BODY, HEADING, CAPTION }
    interface Block {}
    static final class Line implements Block {
        final String text;
        final Style style;
        Line(String value, Style kind) { text = value; style = kind; }
    }
    static final class Table implements Block {
        final List<String> headers;
        final List<List<String>> rows;
        Table(List<String> headings, List<List<String>> data) { headers = headings; rows = data; }
    }
    private enum Kind { ID, STRING, PUNCT }
    private enum Op { STACK, TABLE, COLUMN, TEXT, REF }
    private static final class Token {
        final Kind type;
        final String text;
        Token(Kind kind, String value) { type = kind; text = value; }
    }
    private static final class Node {
        final Op op;
        final String name;
        final List<?> items;
        Node(Op operation, String label, List<?> members) { op = operation; name = label; items = members; }
        @SuppressWarnings("unchecked") <T> List<T> items() { return (List<T>) items; }
    }
    private static final class Invalid extends RuntimeException {
        private static final long serialVersionUID = 1L;
        @Override public synchronized Throwable fillInStackTrace() { return this; }
    }
    private static void require(boolean ok) { if (!ok) throw new Invalid(); }

    /** Returns a complete list of read-only blocks; otherwise preserves the caller's plain text. */
    static List<Block> read(String response) {
        if (response == null || response.length() > 16000) return null;
        String source = response.trim().replace("\r\n", "\n");
        if (source.startsWith("```")) {
            int newline = source.indexOf('\n');
            int closer = source.lastIndexOf('\n');
            if (newline < 0 || closer <= newline || !source.substring(closer + 1).equals("```")) return null;
            String language = source.substring(0, newline).toLowerCase(Locale.ROOT);
            if (!language.equals("```") && !language.equals("```openui") && !language.equals("```openui-lang")) return null;
            source = source.substring(newline + 1, closer).trim();
        }
        if (!source.startsWith("root")) return null;
        try {
            Map<String, Node> plan = new Parser(lex(source)).program();
            Node root = plan.get("root");
            require(root != null && root.op == Op.STACK);
            Reader reader = new Reader(plan);
            reader.walk(root, Collections.singleton("root"), 0);
            reader.used.add("root");
            require(!reader.blocks.isEmpty() && reader.used.equals(plan.keySet()));
            return Collections.unmodifiableList(reader.blocks);
        } catch (Invalid invalid) {
            return null;
        }
    }
    private static boolean alpha(char c) { return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'; }
    private static List<Token> lex(String source) {
        ArrayList<Token> tokens = new ArrayList<>();
        for (int i = 0; i < source.length();) {
            char c = source.charAt(i++);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue;
            require(tokens.size() < 512);
            if ("()[]=,".indexOf(c) >= 0) tokens.add(new Token(Kind.PUNCT, Character.toString(c)));
            else if (alpha(c)) {
                int start = i - 1;
                while (i < source.length() && (alpha(source.charAt(i)) || source.charAt(i) >= '0' && source.charAt(i) <= '9')) i++;
                require(i - start <= 64);
                tokens.add(new Token(Kind.ID, source.substring(start, i)));
            } else if (c == '"') {
                StringBuilder literal = new StringBuilder();
                boolean closed = false;
                while (i < source.length()) {
                    char v = source.charAt(i++);
                    if (v == '"') { closed = true; break; }
                    require(v >= 0x20);
                    if (v == '\\') {
                        require(i < source.length());
                        v = source.charAt(i++);
                        switch (v) {
                            case '"': case '\\': case '/': break;
                            case 'b': v = '\b'; break;
                            case 'f': v = '\f'; break;
                            case 'n': v = '\n'; break;
                            case 'r': v = '\r'; break;
                            case 't': v = '\t'; break;
                            case 'u':
                                require(i + 4 <= source.length());
                                int unit = 0;
                                for (int k = 0; k < 4; k++) {
                                    char h = source.charAt(i++);
                                    int digit = h >= '0' && h <= '9' ? h - '0' : h >= 'a' && h <= 'f' ? h - 'a' + 10
                                            : h >= 'A' && h <= 'F' ? h - 'A' + 10 : -1;
                                    require(digit >= 0);
                                    unit = unit * 16 + digit;
                                }
                                v = (char) unit;
                                break;
                            default: throw new Invalid();
                        }
                    }
                    literal.append(v);
                    require(literal.length() <= 3000);
                }
                require(closed);
                for (int at = 0; at < literal.length(); at++) {
                    char unit = literal.charAt(at);
                    require(!Character.isLowSurrogate(unit));
                    if (Character.isHighSurrogate(unit))
                        require(++at < literal.length() && Character.isLowSurrogate(literal.charAt(at)));
                }
                tokens.add(new Token(Kind.STRING, literal.toString()));
            } else throw new Invalid();
        }
        return tokens;
    }
    private static final class Parser {
        final List<Token> tokens;
        int cursor;
        Parser(List<Token> source) { tokens = source; }
        Map<String, Node> program() {
            Map<String, Node> result = new HashMap<>();
            while (cursor < tokens.size()) {
                String name = read(Kind.ID);
                require(result.size() < 32 && !result.containsKey(name) && take("="));
                result.put(name, expression(0));
            }
            return result;
        }
        boolean take(String punct) {
            if (cursor >= tokens.size()) return false;
            Token t = tokens.get(cursor);
            if (t.type != Kind.PUNCT || !punct.equals(t.text)) return false;
            cursor++;
            return true;
        }
        String read(Kind kind) {
            require(cursor < tokens.size() && tokens.get(cursor).type == kind);
            return tokens.get(cursor++).text;
        }
        Node expression(int depth) {
            require(depth <= 6);
            String name = read(Kind.ID);
            if (!take("(")) return new Node(Op.REF, name, null);
            switch (name) {
                case "Stack": case "Card": case "Table": {
                    require(take("["));
                    List<Node> children = new ArrayList<>();
                    if (!take("]")) {
                        do { require(children.size() < 32); children.add(expression(depth + 1)); } while (take(","));
                        require(take("]"));
                    }
                    require(take(")"));
                    return new Node("Table".equals(name) ? Op.TABLE : Op.STACK, null, children);
                }
                case "Col": {
                    String heading = read(Kind.STRING);
                    require(!heading.isEmpty() && take(",") && take("["));
                    List<String> cells = new ArrayList<>();
                    if (!take("]")) {
                        do { require(cells.size() < 40); cells.add(read(Kind.STRING)); } while (take(","));
                        require(take("]"));
                    }
                    require(take(")"));
                    return new Node(Op.COLUMN, heading, cells);
                }
                case "TextContent": case "CardHeader": {
                    String text = read(Kind.STRING);
                    String second = take(",") ? read(Kind.STRING) : null;
                    require(take(")"));
                    List<Line> lines = new ArrayList<>();
                    if ("CardHeader".equals(name)) {
                        lines.add(new Line(text, Style.HEADING));
                        if (second != null) lines.add(new Line(second, Style.CAPTION));
                    } else {
                        Style kind;
                        switch (second == null ? "default" : second) {
                            case "large": case "large-heavy": case "medium-heavy": kind = Style.HEADING; break;
                            case "small": case "extra-small": case "small-heavy": kind = Style.CAPTION; break;
                            case "medium": case "default": kind = Style.BODY; break;
                            default: throw new Invalid();
                        }
                        lines.add(new Line(text, kind));
                    }
                    return new Node(Op.TEXT, null, lines);
                }
                default: throw new Invalid();
            }
        }
    }
    private static final class Reader {
        final Map<String, Node> plan;
        final Set<String> used = new HashSet<>();
        final List<Block> blocks = new ArrayList<>();
        int visits;
        Reader(Map<String, Node> nodes) { plan = nodes; }
        void count(int depth) { require(depth <= 8 && ++visits <= 256); }
        Node ref(String name, Set<String> chain) {
            require(!chain.contains(name) && plan.containsKey(name));
            used.add(name);
            return plan.get(name);
        }
        Set<String> add(Set<String> chain, String name) {
            Set<String> next = new HashSet<>(chain); next.add(name); return next;
        }
        Node column(Node node, Set<String> chain, int depth) {
            count(depth);
            if (node.op == Op.COLUMN) return node;
            require(node.op == Op.REF);
            return column(ref(node.name, chain), add(chain, node.name), depth + 1);
        }
        void walk(Node node, Set<String> chain, int depth) {
            count(depth);
            switch (node.op) {
                case STACK:
                    for (Node child : node.<Node>items()) walk(child, chain, depth + 1);
                    break;
                case TEXT:
                    require(blocks.size() + node.items.size() <= 32);
                    blocks.addAll(node.<Line>items());
                    break;
                case TABLE: {
                    require(!node.items.isEmpty() && node.items.size() <= 8 && blocks.size() < 32);
                    List<String> headers = new ArrayList<>();
                    List<List<String>> rows = new ArrayList<>();
                    for (Node entry : node.<Node>items()) {
                        Node col = column(entry, chain, depth + 1);
                        if (headers.isEmpty()) for (int i = 0; i < col.items.size(); i++) rows.add(new ArrayList<>());
                        require(col.items.size() == rows.size());
                        headers.add(col.name);
                        List<String> content = col.items();
                        for (int i = 0; i < rows.size(); i++) rows.get(i).add(content.get(i));
                    }
                    blocks.add(new Table(headers, rows));
                    break;
                }
                case REF: walk(ref(node.name, chain), add(chain, node.name), depth + 1); break;
                default: throw new Invalid();
            }
        }
    }
}
