package com.revivedwa.net;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Splits the byte stream carried by WebSocket messages into WhatsApp's 3-byte-length frames. */
public final class FrameReader {
    private byte[] buf = new byte[0];

    public List<byte[]> feed(byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(buf.length + data.length);
        b.write(buf, 0, buf.length);
        b.write(data, 0, data.length);
        buf = b.toByteArray();
        List<byte[]> frames = new ArrayList<byte[]>();
        int pos = 0;
        while (buf.length - pos >= 3) {
            int len = ((buf[pos] & 0xFF) << 16) | ((buf[pos + 1] & 0xFF) << 8) | (buf[pos + 2] & 0xFF);
            if (buf.length - pos - 3 < len) break;
            byte[] f = new byte[len];
            System.arraycopy(buf, pos + 3, f, 0, len);
            frames.add(f);
            pos += 3 + len;
        }
        if (pos > 0) {
            byte[] rest = new byte[buf.length - pos];
            System.arraycopy(buf, pos, rest, 0, rest.length);
            buf = rest;
        }
        return frames;
    }
}
