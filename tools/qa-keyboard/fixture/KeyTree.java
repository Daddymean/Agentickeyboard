package com.ghost.keyboardlab.synthetic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure IME accessibility-tree selector so host unit tests exercise the exact device matcher.
 * Compose KeyButton attaches Role.Button + click semantics to the parent Box while exposing the
 * key glyph on its single non-clickable child Text node.
 */
final class KeyTree {
    static final String KEYBOARD = "com.aistudio.agentickeyboard.vqkymt";
    static final String BUTTON = "android.widget.Button";

    interface Node {
        boolean visible();
        boolean enabled();
        boolean clickable();
        CharSequence pkg();
        CharSequence cls();
        CharSequence text();
        CharSequence desc();
        int left();
        int top();
        int right();
        int bottom();
        int childCount();
        Node child(int index);
    }

    static final class Bounds {
        final int left, top, right, bottom;

        Bounds(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        boolean valid() {
            return left < right && top < bottom
                    && left >= 0 && top >= 0 && right <= 4096 && bottom <= 4096;
        }

        float centerX() { return (left + right) * 0.5f; }
        float centerY() { return (top + bottom) * 0.5f; }
    }

    static final class Lookup {
        final List<Bounds> hits = new ArrayList<>();
        boolean sawSemantics;
        boolean sawUnclickableText;
        boolean sawDescription;
        boolean sawUppercase;

        String detail(int imeWindows, int roots, boolean editorFocused) {
            if (imeWindows == 0) return "ime_window_missing";
            if (roots == 0) return "ime_root_missing";
            if (hits.size() > 1) return "key_ambiguous";
            if (hits.isEmpty()) {
                if (!sawSemantics) return "ime_tree_empty";
                if (sawUnclickableText) return "key_text_unclickable";
                if (sawDescription) return "key_desc_only";
                if (sawUppercase) return "key_uppercase";
                return "key_not_accessible";
            }
            return editorFocused ? "unknown" : "editor_focus_missing";
        }
    }

    private KeyTree() {}

    static Lookup find(List<? extends Node> roots, String label) {
        return find(roots, label, 0);
    }

    static Lookup find(List<? extends Node> roots, String label, float density) {
        Lookup out = new Lookup();
        for (Node root : roots) {
            scan(root, label, out);
        }
        if (out.hits.isEmpty()) {
            for (Node root : roots) {
                findInPinnedGrid(root, label, density, out);
            }
        }
        return out;
    }

    private static final String INVALID = "\u0000";
    private static final String[] LETTER_ROWS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};

    private static final class Row {
        final int top, bottom;
        final List<Node> keys = new ArrayList<>();

        Row(Node n) { top = n.top(); bottom = n.bottom(); }
        Node first() { return keys.get(0); }
        Node last() { return keys.get(keys.size() - 1); }
        int height() { return bottom - top; }
    }

    private static void collect(Node node, List<Node> out) {
        if (node == null) return;
        if (eq(KEYBOARD, node.pkg()) && node.visible() && node.clickable()) out.add(node);
        for (int i = 0; i < node.childCount(); i++) collect(node.child(i), out);
    }

    /**
     * Key label, or "" if Compose pruned the label. Compose 1.12 also moves Role.Button into an
     * empty fake Button child, leaving the clickable parent as android.view.View.
     */
    private static String gridLabel(Node node) {
        if (!node.enabled() || !bounds(node).valid()) return INVALID;
        if (!eq(BUTTON, node.cls()) && !eq("android.view.View", node.cls())) return INVALID;
        if (nonEmpty(node.desc())) return INVALID;
        String result = nonEmpty(node.text()) ? node.text().toString() : "";
        int labels = result.isEmpty() ? 0 : 1;
        int roles = 0;
        for (int i = 0; i < node.childCount(); i++) {
            Node c = node.child(i);
            if (c == null || !eq(KEYBOARD, c.pkg()) || c.clickable() || c.childCount() != 0
                    || nonEmpty(c.desc())) return INVALID;
            if (eq(BUTTON, c.cls()) && !nonEmpty(c.text())) {
                if (++roles > 1) return INVALID;
                continue;
            }
            if (!c.visible() || !c.enabled() || !nonEmpty(c.text())) return INVALID;
            if (++labels > 1) return INVALID;
            result = c.text().toString();
        }
        return result;
    }

    private static Bounds bounds(Node n) {
        return new Bounds(n.left(), n.top(), n.right(), n.bottom());
    }

    private static boolean adjacent(Row upper, Row lower) {
        int gap = lower.top - upper.bottom;
        return lower.top > upper.top && gap >= -4
                && gap <= Math.max(upper.height(), lower.height());
    }

    private static boolean validRow(Row row, int count, int left, int right) {
        if (row.keys.size() != count) return false;
        float pitch = (right - left) / 10f;
        if (Math.abs(row.first().left() - left) > pitch
                || Math.abs(row.last().right() - right) > pitch) return false;
        for (int i = 0; i < row.keys.size(); i++) {
            Node n = row.keys.get(i);
            if (INVALID.equals(gridLabel(n))) return false;
            if (i > 0) {
                int gap = n.left() - row.keys.get(i - 1).right();
                if (gap < -4 || gap > pitch) return false;
            }
        }
        return true;
    }

    /**
     * The pinned keyboard enlarges letter touch targets. Compose uses those enlarged bounds to
     * prune accessibility nodes, removing most letter labels. Reconstruct only the known pinned
     * lowercase QWERTY grid, validating its anchors and every remaining label. No fixed screen
     * coordinates are used; the remaining accessibility bounds themselves are clipped and shifted,
     * so letter taps are centered using the centered rows of the actual keyboard layout.
     */
    private static void findInPinnedGrid(Node root, String label, float density, Lookup out) {
        boolean letter = label.length() == 1 && label.charAt(0) >= 'a' && label.charAt(0) <= 'z';
        if (!letter && !label.equals("Space") && !label.equals("\u232b")) return;
        List<Node> nodes = new ArrayList<>();
        collect(root, nodes);
        Collections.sort(nodes, (a, b) -> a.top() != b.top()
                ? Integer.compare(a.top(), b.top()) : Integer.compare(a.left(), b.left()));
        List<Row> rows = new ArrayList<>();
        for (Node n : nodes) {
            Row found = null;
            for (Row row : rows) {
                if (Math.abs(row.top - n.top()) <= 2 && Math.abs(row.bottom - n.bottom()) <= 2) {
                    found = row;
                    break;
                }
            }
            if (found == null) {
                found = new Row(n);
                rows.add(found);
            }
            found.keys.add(n);
        }
        for (Row row : rows) {
            Collections.sort(row.keys, (a, b) -> Integer.compare(a.left(), b.left()));
        }
        List<Row> grid = new ArrayList<>();
        // Toolbar rows may have slightly different heights; restrict matching to the four
        // consecutive rows ending at the command row.
        for (int i = 3; i < rows.size(); i++) {
            Row top = rows.get(i - 3), middle = rows.get(i - 2);
            Row bottom = rows.get(i - 1), command = rows.get(i);
            if (bottom.keys.size() != 9 || command.keys.size() != 7) continue;
            if (!"\u232b".equals(gridLabel(bottom.last()))) continue;
            String shift = gridLabel(bottom.first());
            if (!"\u2b06".equals(shift) && !"\u21e7".equals(shift) && !"\u21ea".equals(shift)) continue;
            if (!"?123".equals(gridLabel(command.first()))
                    || !"Space".equals(gridLabel(command.keys.get(4)))
                    || !"Enter".equals(gridLabel(command.last()))) continue;
            if (!adjacent(top, middle) || !adjacent(middle, bottom)
                    || !adjacent(bottom, command)) continue;

            int left = Math.min(Math.min(top.first().left(), middle.first().left()),
                    Math.min(bottom.first().left(), command.first().left()));
            int right = Math.max(Math.max(top.last().right(), middle.last().right()),
                    Math.max(bottom.last().right(), command.last().right()));
            if (right <= left || !validRow(top, 10, left, right)
                    || !validRow(middle, 9, left, right) || !validRow(bottom, 9, left, right)
                    || !validRow(command, 7, left, right)) continue;

            grid.clear();
            grid.add(top); grid.add(middle); grid.add(bottom);
            boolean lower = "\u21e7".equals(shift);
            boolean valid = true;
            int anchors = 0;
            for (int r = 0; r < 3; r++) {
                int offset = r == 2 ? 1 : 0;
                int rowAnchors = 0;
                for (int c = 0; c < LETTER_ROWS[r].length(); c++) {
                    String actual = gridLabel(grid.get(r).keys.get(c + offset));
                    String expected = String.valueOf(LETTER_ROWS[r].charAt(c));
                    if (actual.isEmpty()) continue;
                    rowAnchors++;
                    if (!actual.equals(lower ? expected : expected.toUpperCase(java.util.Locale.ROOT))) {
                        valid = false;
                    }
                }
                if (r < 2 && rowAnchors == 0) valid = false;
                anchors += rowAnchors;
            }
            if (!valid || anchors < 2) continue;
            if (letter && !lower) {
                out.sawUppercase = true;
                continue;
            }

            float pitch = (right - left) / 10f;
            float center = (left + right) / 2f;
            if (letter) {
                for (int r = 0; r < 3; r++) {
                    int c = LETTER_ROWS[r].indexOf(label.charAt(0));
                    if (c < 0) continue;
                    Row row = grid.get(r);
                    float x = center + (c - (LETTER_ROWS[r].length() - 1) / 2f) * pitch;
                    out.hits.add(tapBounds(x, (row.top + row.bottom) / 2f, pitch / 4f));
                }
            } else if (label.equals("Space")) {
                out.hits.add(bounds(command.keys.get(4)));
            } else {
                Node backspace = bottom.last();
                if (density > 0) {
                    float keyWidth = pitch - 4f * density;
                    // Backspace is 1.375 times a letter key's width, to the right of m.
                    float m = center + 3f * pitch;
                    float x = m + pitch + (0.375f * keyWidth / 2f);
                    out.hits.add(tapBounds(x, (bottom.top + bottom.bottom) / 2f, pitch / 4f));
                } else {
                    out.hits.add(bounds(backspace));
                }
            }
        }
    }

    private static Bounds tapBounds(float x, float y, float half) {
        int h = Math.max(1, Math.round(half));
        return new Bounds(Math.round(x) - h, Math.round(y) - h,
                Math.round(x) + h, Math.round(y) + h);
    }

    private static void scan(Node node, String label, Lookup out) {
        if (node == null) return;
        int count = node.childCount();
        Node[] children = new Node[count];
        for (int i = 0; i < count; i++) {
            children[i] = node.child(i);
        }
        if (eq(KEYBOARD, node.pkg()) && node.visible()) {
            CharSequence text = node.text(), desc = node.desc();
            if (node.clickable() || nonEmpty(text) || nonEmpty(desc)) {
                out.sawSemantics = true;
            }
            if (eq(label, text) && !node.clickable()) {
                out.sawUnclickableText = true;
            }
            if (eq(label, desc)) {
                out.sawDescription = true;
            }
            if (node.enabled() && node.clickable() && eq(BUTTON, node.cls())
                    && hasKeyLabel(node, children, label)) {
                Bounds b = new Bounds(node.left(), node.top(), node.right(), node.bottom());
                if (b.valid()) out.hits.add(b);
            }
        }
        for (Node child : children) {
            scan(child, label, out);
        }
    }

    private static boolean hasKeyLabel(Node node, Node[] children, String label) {
        CharSequence direct = node.text();
        if (nonEmpty(direct)) return eq(label, direct);
        if (children.length != 1) return false;
        Node child = children[0];
        return child != null && child.visible() && child.enabled() && !child.clickable()
                && eq(KEYBOARD, child.pkg()) && eq(label, child.text());
    }

    private static boolean eq(String expected, CharSequence actual) {
        return actual != null && expected.contentEquals(actual);
    }

    private static boolean nonEmpty(CharSequence value) {
        return value != null && value.length() > 0;
    }
}
