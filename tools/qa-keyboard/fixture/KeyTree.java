package com.ghost.keyboardlab.synthetic;

import java.util.ArrayList;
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

        String detail(int imeWindows, int roots, boolean editorFocused) {
            if (imeWindows == 0) return "ime_window_missing";
            if (roots == 0) return "ime_root_missing";
            if (hits.size() > 1) return "key_ambiguous";
            if (hits.isEmpty()) {
                if (!sawSemantics) return "ime_tree_empty";
                if (sawUnclickableText) return "key_text_unclickable";
                if (sawDescription) return "key_desc_only";
                return "key_not_accessible";
            }
            return editorFocused ? "unknown" : "editor_focus_missing";
        }
    }

    private KeyTree() {}

    static Lookup find(List<? extends Node> roots, String label) {
        Lookup out = new Lookup();
        for (Node root : roots) {
            scan(root, label, out);
        }
        return out;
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
