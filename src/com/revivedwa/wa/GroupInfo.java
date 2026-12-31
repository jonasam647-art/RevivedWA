package com.revivedwa.wa;

import java.util.ArrayList;
import java.util.List;

/** What we know about one group: its name and who is in it. */
public final class GroupInfo {
    public static final class Member {
        public String jid;       // as the group addresses them (LID or phone number), user level
        public String pn;        // phone-number form if we were told
        public String lid;       // LID form if we were told
        public boolean admin;
    }

    public String jid;           // 123456@g.us
    public String subject = "";
    public boolean lidMode;      // the group addresses its members by LID
    public long updated;
    public final List<Member> members = new ArrayList<Member>();

    /** Compact text form for storage. */
    public String encodeMembers() {
        StringBuilder sb = new StringBuilder();
        for (Member m : members) {
            sb.append(m.jid).append('|').append(m.pn == null ? "" : m.pn).append('|').append(m.lid == null ? "" : m.lid).append('|').append(m.admin ? '1' : '0').append('\n');
        }
        return sb.toString();
    }

    public void decodeMembers(String s) {
        members.clear();
        if (s == null) return;
        for (String line : s.split("\n")) {
            if (line.length() == 0) continue;
            String[] p = line.split("\\|", -1);
            if (p.length < 4) continue;
            Member m = new Member();
            m.jid = p[0]; m.pn = p[1].length() == 0 ? null : p[1]; m.lid = p[2].length() == 0 ? null : p[2]; m.admin = "1".equals(p[3]);
            members.add(m);
        }
    }
}
