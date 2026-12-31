import com.revivedwa.wa.EmojiIndex;
import java.io.*;
import java.util.*;

public class TestEmoji {
    static int fails = 0;
    static void check(boolean ok, String m) { System.out.println((ok ? "ok   " : "FAIL ") + m); if (!ok) fails++; }
    static String s(int... cps) { StringBuilder b = new StringBuilder(); for (int c : cps) b.appendCodePoint(c); return b.toString(); }
    public static void main(String[] a) throws Exception {
        EmojiIndex x = EmojiIndex.load(new FileInputStream("../assets/emoji/emoji.idx"));
        check(x.cellCount() == 3786, "index has " + x.cellCount() + " cells");
        int total = 0; for (int i = 0; i < EmojiIndex.CATEGORIES.length; i++) total += x.pickerCells(i).size();
        check(total > 1800, "picker lists " + total + " emoji");
        String t1 = "hi " + s(0x1F600) + " there";
        List<EmojiIndex.Match> m = x.scan(t1);
        check(m.size() == 1 && m.get(0).start == 3 && m.get(0).end == 5, "plain grinning face found at 3..5");
        m = x.scan("love " + s(0x2764, 0xFE0F) + " and " + s(0x2764));
        check(m.size() == 1, "red heart with FE0F is emoji, a bare 2764 stays text (" + m.size() + ")");
        m = x.scan("flag " + s(0x1F1EF, 0x1F1F5) + s(0x1F1FA, 0x1F1F8));
        check(m.size() == 2, "two flags (JP, US) are two emoji");
        m = x.scan(s(0x1F44D, 0x1F3FD));
        check(m.size() == 1 && m.get(0).end == 4, "thumbs up with skin tone is one emoji");
        m = x.scan(s(0x1F469, 0x200D, 0x1F4BB));
        check(m.size() == 1 && m.get(0).end == 5, "woman technologist (ZWJ) is one emoji");
        m = x.scan(s(0x1F468, 0x200D, 0x1F469, 0x200D, 0x1F467, 0x200D, 0x1F466));
        check(m.size() == 1, "family of four is one emoji");
        m = x.scan("1 2 3 #4 *" + s(0x31, 0xFE0F, 0x20E3) + " " + s(0x23, 0xFE0F, 0x20E3));
        check(m.size() == 2, "digits stay text, keycap 1 and keycap # are emoji (" + m.size() + ")");
        m = x.scan("(c) \u00A9 \u00AE \u2122");
        check(m.size() == 0, "text-style symbols without FE0F are left as text");
        m = x.scan("\u00A9\uFE0F");
        check(m.size() == 1, "copyright with FE0F is an emoji");
        check(x.emojiOnlyCount(s(0x1F602, 0x1F602, 0x20, 0x1F602)) == 3, "emoji-only message counts 3");
        check(x.emojiOnlyCount("lol " + s(0x1F602)) == -1, "mixed message is not emoji-only");
        m = x.scan("\u0627\u0644\u0633\u0644\u0627\u0645 " + s(0x1F64F) + " \u0645\u0631\u062d\u0628\u0627");
        check(m.size() == 1, "emoji between Arabic words found");
        String ins = x.textOf(x.pickerCells(0).get(0));
        check(x.scan(ins).size() == 1, "picker text of the first emoji matches itself: " + ins);
        // every picker entry must find itself
        int bad = 0;
        for (int c = 0; c < EmojiIndex.CATEGORIES.length; c++) for (int cell : x.pickerCells(c)) {
            List<EmojiIndex.Match> mm = x.scan(x.textOf(cell));
            if (mm.size() != 1 || mm.get(0).cell != cell || mm.get(0).end != x.textOf(cell).length()) bad++;
        }
        check(bad == 0, "all " + total + " picker emoji round-trip through the matcher (bad=" + bad + ")");
        System.out.println("FAILURES: " + fails);
    }
}
