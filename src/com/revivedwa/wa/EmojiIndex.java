package com.revivedwa.wa;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Knows which emoji we have artwork for and finds them in text (longest match, so flags, skin tones, keycaps and
 * family sequences come out as one emoji). Pure Java so it can be tested on a PC.
 */
public final class EmojiIndex {
    private static final class Node {
        HashMap<Integer, Node> kids;
        int cell = -1;
        boolean needsVs;       // a lone text-style symbol (like the copyright sign) only counts as emoji with U+FE0F after it
    }

    public static final String[] CATEGORIES = { "smileys", "people", "animals", "food", "travel", "activities", "objects", "symbols", "flags" };

    private final Node root = new Node();
    private final List<String> cellText = new ArrayList<String>();        // what to insert for a cell (with U+FE0F where WhatsApp uses it)
    private final List<List<Integer>> picker = new ArrayList<List<Integer>>();
    private int maxCell;

    public EmojiIndex() { for (int i = 0; i < CATEGORIES.length; i++) picker.add(new ArrayList<Integer>()); }

    public static EmojiIndex load(InputStream in) throws IOException {
        EmojiIndex x = new EmojiIndex();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String line;
        int cell = 0;
        while ((line = r.readLine()) != null) {
            if (line.length() == 0 || line.charAt(0) == '#') continue;
            String[] p = line.split("\\|");
            if (p.length < 3) { cell++; continue; }
            x.add(cell, p[0], p[1], p[2]);
            cell++;
        }
        x.maxCell = cell;
        return x;
    }

    private void add(int cell, String kind, String category, String unified) {
        String[] hex = unified.split("-");
        StringBuilder text = new StringBuilder();
        List<Integer> key = new ArrayList<Integer>();
        boolean hadVs = false;
        for (String h : hex) {
            int cp = Integer.parseInt(h, 16);
            text.appendCodePoint(cp);
            if (cp == 0xFE0F) hadVs = true; else key.add(Integer.valueOf(cp));
        }
        cellText.add(text.toString());
        Node n = root;
        for (Integer cp : key) {
            if (n.kids == null) n.kids = new HashMap<Integer, Node>();
            Node k = n.kids.get(cp);
            if (k == null) { k = new Node(); n.kids.put(cp, k); }
            n = k;
        }
        n.cell = cell;
        n.needsVs = key.size() == 1 && key.get(0).intValue() < 0x1F000 && hadVs;
        if (kind.equals("P")) {
            for (int i = 0; i < CATEGORIES.length; i++) if (CATEGORIES[i].equals(category)) picker.get(i).add(Integer.valueOf(cell));
        }
    }

    public int cellCount() { return cellText.size(); }
    public String textOf(int cell) { return cellText.get(cell); }
    public List<Integer> pickerCells(int category) { return picker.get(category); }

    /** One emoji found in a text. */
    public static final class Match {
        public final int start, end, cell;
        Match(int start, int end, int cell) { this.start = start; this.end = end; this.cell = cell; }
    }

    /** The longest emoji starting exactly at index i, or null. */
    public Match matchAt(CharSequence s, int i) {
        Node n = root;
        int j = i, len = s.length(), bestEnd = -1, bestCell = -1;
        while (j < len) {
            int cp = Character.codePointAt(s, j);
            int w = Character.charCount(cp);
            if (cp == 0xFE0F) {
                if (n == root) break;
                j += w;
                if (n.cell >= 0) { bestEnd = j; bestCell = n.cell; }
                continue;
            }
            Node k = n.kids == null ? null : n.kids.get(Integer.valueOf(cp));
            if (k == null) break;
            n = k;
            j += w;
            if (n.cell >= 0 && !n.needsVs) { bestEnd = j; bestCell = n.cell; }
        }
        return bestEnd < 0 ? null : new Match(i, bestEnd, bestCell);
    }

    public List<Match> scan(CharSequence s) {
        List<Match> out = new ArrayList<Match>();
        int i = 0, len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            // fast skip of ordinary text: emoji start in these ranges (digits/#/* start keycaps)
            if (c < 0x23 || (c > 0x39 && c < 0xA9) || (c > 0xAE && c < 0x203C && c != 0x2122 && c != 0x2139)) { i++; continue; }
            Match m = matchAt(s, i);
            if (m != null) { out.add(m); i = m.end; }
            else i += Character.charCount(Character.codePointAt(s, i));
        }
        return out;
    }

    /** How many emoji, if the text is nothing but emoji (and spaces); otherwise -1. */
    public int emojiOnlyCount(CharSequence s) {
        List<Match> ms = scan(s);
        if (ms.isEmpty()) return -1;
        int covered = 0;
        for (Match m : ms) covered += m.end - m.start;
        for (int i = 0; i < s.length(); i++) if (Character.isWhitespace(s.charAt(i))) covered++;
        return covered >= s.length() ? ms.size() : -1;
    }
}
