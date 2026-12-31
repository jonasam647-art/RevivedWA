package com.revivedwa.net;

import com.revivedwa.wa.Config;
import com.revivedwa.wa.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Map;

/** Tiny HTTP/1.1 client (Connection: close) for media up/downloads, reaching the server the same way as the chat connection. */
public final class HttpsClient {
    private HttpsClient() {}

    public static final class Response {
        public int status;
        public String location;
        public byte[] body = new byte[0];   // only for small responses (uploads)
    }

    public interface Progress { void onBytes(long done, long total); }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 16384) throw new IOException("HTTP header line too long");
        }
        if (c < 0 && sb.length() == 0) throw new EOFException("connection closed before the server answered");
        return sb.toString();
    }

    /**
     * Performs a request. The body (if any) is the whole of bodyFile. If sinkFile is given the response body is
     * written there, otherwise it is kept in memory (limited to 1 MB).
     */
    public static Response request(Config cfg, String method, String host, String pathAndQuery, Map<String, String> headers,
                                   File bodyFile, File sinkFile, Progress progress) throws IOException {
        Socket s = Connector.openSocket(cfg, host, 443);
        try {
            s.setSoTimeout(45000);
            OutputStream out = s.getOutputStream();
            InputStream in = new BufferedInputStream(s.getInputStream(), 16384);
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("Host", host);
            h.put("Connection", "close");
            h.put("Accept", "*/*");
            h.put("User-Agent", "Mozilla/5.0 (Linux; U; Android 2.3.5)");
            if (headers != null) h.putAll(headers);
            long bodyLen = bodyFile == null ? 0 : bodyFile.length();
            if (bodyFile != null || method.equals("POST")) h.put("Content-Length", String.valueOf(bodyLen));
            StringBuilder rq = new StringBuilder(method).append(' ').append(pathAndQuery).append(" HTTP/1.1\r\n");
            for (Map.Entry<String, String> e : h.entrySet()) rq.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            rq.append("\r\n");
            out.write(rq.toString().getBytes("ISO-8859-1"));
            if (bodyFile != null) {
                InputStream bi = new FileInputStream(bodyFile);
                try {
                    byte[] buf = new byte[16384];
                    long sent = 0;
                    int n;
                    while ((n = bi.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        sent += n;
                        if (progress != null) progress.onBytes(sent, bodyLen);
                    }
                } finally { bi.close(); }
            }
            out.flush();

            Response r = new Response();
            String status = readLine(in);
            String[] sp = status.split(" ");
            if (sp.length < 2 || !sp[0].startsWith("HTTP/")) throw new IOException("not an HTTP answer: " + status);
            try { r.status = Integer.parseInt(sp[1]); } catch (NumberFormatException e) { throw new IOException("bad HTTP status: " + status); }
            long contentLength = -1;
            boolean chunked = false;
            String line;
            while ((line = readLine(in)).length() > 0) {
                int c = line.indexOf(':');
                if (c <= 0) continue;
                String k = line.substring(0, c).trim().toLowerCase();
                String v = line.substring(c + 1).trim();
                if (k.equals("content-length")) { try { contentLength = Long.parseLong(v); } catch (NumberFormatException ignored) { } }
                else if (k.equals("transfer-encoding") && v.toLowerCase().indexOf("chunked") >= 0) chunked = true;
                else if (k.equals("location")) r.location = v;
            }
            boolean wantBody = r.status == 200 || r.status >= 400;
            OutputStream sink = null;
            ByteArrayOutputStream mem = null;
            if (wantBody) {
                if (sinkFile != null && r.status == 200) sink = new FileOutputStream(sinkFile);
                else { mem = new ByteArrayOutputStream(); sink = mem; }
            }
            try {
                if (wantBody) {
                    long done = 0;
                    byte[] buf = new byte[16384];
                    if (chunked) {
                        while (true) {
                            String sz = readLine(in).trim();
                            int semi = sz.indexOf(';');
                            if (semi >= 0) sz = sz.substring(0, semi);
                            long n = Long.parseLong(sz.length() == 0 ? "0" : sz, 16);
                            if (n == 0) break;
                            while (n > 0) {
                                int rd = in.read(buf, 0, (int) Math.min(buf.length, n));
                                if (rd < 0) throw new EOFException("connection closed in the middle of the download");
                                sink.write(buf, 0, rd);
                                n -= rd; done += rd;
                                if (progress != null) progress.onBytes(done, contentLength);
                                if (mem != null && mem.size() > (1 << 20)) throw new IOException("response too large");
                            }
                            readLine(in);
                        }
                    } else {
                        long left = contentLength;
                        while (left != 0) {
                            int rd = in.read(buf, 0, left < 0 ? buf.length : (int) Math.min(buf.length, left));
                            if (rd < 0) {
                                if (left > 0) throw new EOFException("connection closed in the middle of the download");
                                break;
                            }
                            sink.write(buf, 0, rd);
                            done += rd;
                            if (left > 0) left -= rd;
                            if (progress != null) progress.onBytes(done, contentLength);
                            if (mem != null && mem.size() > (1 << 20)) throw new IOException("response too large");
                        }
                    }
                }
            } finally {
                if (sink != null) sink.close();
            }
            if (mem != null) r.body = mem.toByteArray();
            Log.d("http", method + " " + host + " -> " + r.status);
            return r;
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }
}
