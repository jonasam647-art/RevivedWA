package com.revivedwa.signal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The current ratchet state plus a few archived ones (for late messages after a session reset). */
final class SessionRecord {
    static final int MAX_PREVIOUS = 8;
    SessionState current;
    final List<SessionState> previous = new ArrayList<SessionState>();

    void archiveCurrent() {
        if (current == null) return;
        previous.add(0, current);
        while (previous.size() > MAX_PREVIOUS) previous.remove(previous.size() - 1);
        current = null;
    }

    byte[] serialize() {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeInt(1);
            o.writeBoolean(current != null);
            if (current != null) current.write(o);
            o.writeInt(previous.size());
            for (SessionState s : previous) s.write(o);
            return b.toByteArray();
        } catch (IOException e) { throw new RuntimeException(e); }
    }

    static SessionRecord deserialize(byte[] data) throws SignalException {
        try {
            DataInputStream i = new DataInputStream(new ByteArrayInputStream(data));
            if (i.readInt() != 1) throw new SignalException("unknown session format");
            SessionRecord r = new SessionRecord();
            if (i.readBoolean()) r.current = SessionState.read(i);
            int n = i.readInt();
            for (int a = 0; a < n; a++) r.previous.add(SessionState.read(i));
            return r;
        } catch (IOException e) { throw new SignalException("corrupt session record"); }
    }
}
