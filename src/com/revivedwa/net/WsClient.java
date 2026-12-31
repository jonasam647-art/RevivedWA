package com.revivedwa.net;

import com.revivedwa.crypto.Hash;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/** Minimal RFC 6455 WebSocket client over an already-connected socket. */
public final class WsClient {
    public static class HandshakeException extends IOException {
        public final int status;
        public HandshakeException(int status, String m) { super(m); this.status = status; }
    }

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private volatile boolean closed;

    public WsClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new BufferedInputStream(socket.getInputStream(), 8192);
        this.out = socket.getOutputStream();
    }

    public void handshake(String host, String path, String origin) throws IOException {
        String key = Hash.base64(Hash.random(16));
        StringBuilder rq = new StringBuilder();
        rq.append("GET ").append(path).append(" HTTP/1.1\r\n");
        rq.append("Host: ").append(host).append("\r\n");
        rq.append("Upgrade: websocket\r\nConnection: Upgrade\r\n");
        rq.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        rq.append("Sec-WebSocket-Version: 13\r\n");
        rq.append("Origin: ").append(origin).append("\r\n");
        rq.append("Cache-Control: no-cache\r\nPragma: no-cache\r\n");
        rq.append("User-Agent: Mozilla/5.0 (Linux; U; Android 2.3.5)\r\n\r\n");
        out.write(rq.toString().getBytes("US-ASCII"));
        out.flush();

        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int c = in.read();
            if (c < 0) throw new EOFException("connection closed before the server answered (" + head.size() + " bytes received)");
            head.write(c);
            if (head.size() > 16384) throw new IOException("HTTP response header too large");
            if ((c == '\r' && (state == 0 || state == 2)) || (c == '\n' && (state == 1 || state == 3))) state++;
            else state = (c == '\r') ? 1 : 0;
        }
        String text = new String(head.toByteArray(), "ISO-8859-1");
        String[] lines = text.split("\r\n");
        String status = lines[0];
        int code = -1;
        String[] sp = status.split(" ");
        if (sp.length >= 2) { try { code = Integer.parseInt(sp[1]); } catch (NumberFormatException ignored) { } }
        if (code != 101) {
            String shown = text.length() > 400 ? text.substring(0, 400) : text;
            throw new HandshakeException(code, "server answered \"" + status + "\"\n" + shown.trim());
        }
        String expect = Hash.base64(Hash.sha1(( key + GUID).getBytes("US-ASCII")));
        String got = null;
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0 && lines[i].substring(0, c).trim().equalsIgnoreCase("Sec-WebSocket-Accept")) got = lines[i].substring(c + 1).trim();
        }
        if (got == null || !got.equals(expect)) throw new HandshakeException(101, "WebSocket accept key mismatch");
    }

    public synchronized void sendBinary(byte[] payload) throws IOException {
        writeFrame(0x2, payload);
    }

    private synchronized void writeFrame(int opcode, byte[] payload) throws IOException {
        if (closed) throw new IOException("socket closed");
        ByteArrayOutputStream f = new ByteArrayOutputStream(payload.length + 14);
        f.write(0x80 | opcode);
        int n = payload.length;
        if (n < 126) f.write(0x80 | n);
        else if (n < 65536) { f.write(0x80 | 126); f.write(n >> 8); f.write(n); }
        else { f.write(0x80 | 127); for (int i = 7; i >= 0; i--) f.write(i >= 4 ? 0 : (n >> (i * 8))); }
        byte[] mask = Hash.random(4);
        f.write(mask, 0, 4);
        byte[] m = new byte[n];
        for (int i = 0; i < n; i++) m[i] = (byte) (payload[i] ^ mask[i & 3]);
        f.write(m, 0, n);
        out.write(f.toByteArray());
        out.flush();
    }

    private void readFully(byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int r = in.read(b, off, len);
            if (r < 0) throw new EOFException("connection closed by the other side");
            off += r; len -= r;
        }
    }

    /** Next complete binary/text message; null when the server closed the connection cleanly. */
    public byte[] readMessage() throws IOException {
        ByteArrayOutputStream msg = null;
        while (true) {
            int b0 = in.read();
            if (b0 < 0) throw new EOFException("connection closed by the other side");
            int b1 = in.read();
            if (b1 < 0) throw new EOFException("connection closed by the other side");
            boolean fin = (b0 & 0x80) != 0;
            int op = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) { byte[] e = new byte[2]; readFully(e, 0, 2); len = ((e[0] & 0xFF) << 8) | (e[1] & 0xFF); }
            else if (len == 127) { byte[] e = new byte[8]; readFully(e, 0, 8); len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | (e[i] & 0xFF); }
            if (len > (1 << 25)) throw new IOException("WebSocket frame too large: " + len);
            byte[] mk = null;
            if (masked) { mk = new byte[4]; readFully(mk, 0, 4); }
            byte[] data = new byte[(int) len];
            readFully(data, 0, data.length);
            if (mk != null) for (int i = 0; i < data.length; i++) data[i] ^= mk[i & 3];
            if (op == 0x8) { try { writeFrame(0x8, new byte[0]); } catch (IOException ignored) { } closed = true; return null; }
            if (op == 0x9) { writeFrame(0xA, data); continue; }
            if (op == 0xA) continue;
            if (op == 0x1 || op == 0x2) { msg = new ByteArrayOutputStream(); }
            else if (op != 0x0 || msg == null) throw new IOException("unexpected WebSocket opcode " + op);
            msg.write(data, 0, data.length);
            if (fin) return msg.toByteArray();
        }
    }

    public void setTimeout(int ms) {
        try { socket.setSoTimeout(ms); } catch (IOException ignored) { }
    }

    public void close() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
    }

    public boolean isClosed() { return closed; }
}
