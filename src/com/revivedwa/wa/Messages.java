package com.revivedwa.wa;

import com.revivedwa.crypto.Hash;
import com.revivedwa.proto.Pb;
import java.io.UnsupportedEncodingException;
import java.util.List;

/** Encoding and decoding of the few waE2E.Message shapes stage 2 handles (plain text). */
public final class Messages {
    private Messages() {}

    public static final class Decoded {
        public String text;          // null if we can't show it
        public String kind = "unknown";
        public String deviceSentDestination; // set for messages sent from our own other devices
        public byte[] skdm;          // group sender-key distribution (ignored for now)
        public Media media;          // set for image messages
        /** When the message is a reply: the answered message's id, its author (jid text) and a short preview. */
        public String replyId, replyParticipant, replyPreview;
        /** kind "revoke": the id of the message the sender deleted for everyone. */
        public String revokeId;
        /** kind "reaction": the message reacted to, and the emoji ("" = the reaction was removed). */
        public String reactionId, reactionEmoji;
    }

    private static byte[] utf8(String s) {
        try { return s.getBytes("UTF-8"); } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    private static String str(byte[] b) {
        try { return new String(b, "UTF-8"); } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    public static byte[] text(String t) {
        return new Pb.Writer().string(1, t).toBytes();
    }

    /**
     * A reply: ExtendedTextMessage with ContextInfo { stanzaID, participant, quotedMessage }.
     * @param quotedText what to show as the quoted message (WhatsApp shows it above the reply)
     */
    public static byte[] reply(String text, String quotedId, String quotedAuthorJid, String quotedText) {
        Pb.Writer ctx = new Pb.Writer().string(1, quotedId);
        if (quotedAuthorJid != null) ctx.string(2, quotedAuthorJid);
        ctx.message(3, new Pb.Writer().string(1, quotedText == null ? "" : quotedText));
        Pb.Writer ext = new Pb.Writer().string(1, text).message(17, ctx);
        return new Pb.Writer().message(6, ext).toBytes();
    }

    /** One line describing a message, for the quoted part of a reply and for the chat list. */
    public static String preview(Decoded q) {
        if (q == null) return "";
        if (q.text != null && q.text.length() > 0 && "text".equals(q.kind)) return q.text;
        String cap = q.media != null && q.media.caption != null ? q.media.caption : "";
        String label;
        if ("image".equals(q.kind)) label = "Photo";
        else if ("video".equals(q.kind)) label = "Video";
        else if ("audio".equals(q.kind)) label = "Voice message";
        else if ("sticker".equals(q.kind)) label = "Sticker";
        else if ("document".equals(q.kind)) label = "Document" + (q.media != null && q.media.fileName != null ? ": " + q.media.fileName : "");
        else label = "Message";
        return cap.length() > 0 ? label + ": " + cap : label;
    }

    private static void attachContext(Decoded d, List<Pb.Field> f, int field) {
        try {
            byte[] sub = Pb.getBytes(f, field);
            if (sub == null) return;
            byte[] ctx = Pb.getBytes(Pb.parse(sub), 17);
            if (ctx == null) return;
            List<Pb.Field> cf = Pb.parse(ctx);
            byte[] id = Pb.getBytes(cf, 1);
            if (id == null) return;
            d.replyId = str(id);
            byte[] part = Pb.getBytes(cf, 2);
            if (part != null) d.replyParticipant = str(part);
            byte[] quoted = Pb.getBytes(cf, 3);
            d.replyPreview = quoted == null ? "" : preview(decode(quoted));
        } catch (RuntimeException ignored) { }
    }

    /** The copy for our own other devices: a DeviceSentMessage wrapping the real message. */
    public static byte[] deviceSent(String destinationJid, byte[] message) {
        return new Pb.Writer().message(31, new Pb.Writer().string(1, destinationJid).bytes(2, message)).toBytes();
    }

    public static byte[] image(Media m) {
        Pb.Writer w = new Pb.Writer();
        w.string(1, m.url == null ? "" : m.url);
        w.string(2, m.mime);
        if (m.caption != null && m.caption.length() > 0) w.string(3, m.caption);
        w.bytes(4, m.sha);
        w.uint(5, m.length);
        w.uint(6, m.height);
        w.uint(7, m.width);
        w.bytes(8, m.key);
        w.bytes(9, m.encSha);
        if (m.directPath != null) w.string(11, m.directPath);
        w.uint(12, m.keyTimestamp);
        if (m.thumb != null) w.bytes(16, m.thumb);
        return new Pb.Writer().message(3, w).toBytes();
    }

    public static byte[] audio(Media m) {
        Pb.Writer w = new Pb.Writer();
        w.string(1, m.url == null ? "" : m.url);
        w.string(2, m.mime);
        w.bytes(3, m.sha);
        w.uint(4, m.length);
        w.uint(5, m.seconds);
        w.bool(6, m.ptt);
        w.bytes(7, m.key);
        w.bytes(8, m.encSha);
        if (m.directPath != null) w.string(9, m.directPath);
        w.uint(10, m.keyTimestamp);
        if (m.waveform != null) w.bytes(19, m.waveform);
        return new Pb.Writer().message(8, w).toBytes();
    }

    public static byte[] video(Media m) {
        Pb.Writer w = new Pb.Writer();
        w.string(1, m.url == null ? "" : m.url);
        w.string(2, m.mime);
        w.bytes(3, m.sha);
        w.uint(4, m.length);
        w.uint(5, m.seconds);
        w.bytes(6, m.key);
        if (m.caption != null && m.caption.length() > 0) w.string(7, m.caption);
        w.uint(9, m.height);
        w.uint(10, m.width);
        w.bytes(11, m.encSha);
        if (m.directPath != null) w.string(13, m.directPath);
        w.uint(14, m.keyTimestamp);
        if (m.thumb != null) w.bytes(16, m.thumb);
        if (m.sidecar != null) w.bytes(18, m.sidecar);
        return new Pb.Writer().message(9, w).toBytes();
    }

    /** "Delete for everyone": a ProtocolMessage of type REVOKE naming one of our own messages. */
    public static byte[] revoke(String chat, String targetId) {
        Pb.Writer key = new Pb.Writer().string(1, chat).uint(2, 1).string(3, targetId);
        return new Pb.Writer().message(12, new Pb.Writer().message(1, key).uint(2, 0)).toBytes();
    }

    /** waE2E.ReactionMessage (field 46). participant is only for someone else's message in a group; "" removes. */
    public static byte[] reaction(String chat, String targetId, boolean targetFromMe, String participant, String emoji, long ms) {
        Pb.Writer key = new Pb.Writer().string(1, chat).uint(2, targetFromMe ? 1 : 0).string(3, targetId);
        if (participant != null) key.string(4, participant);
        return new Pb.Writer().message(46, new Pb.Writer().message(1, key).string(2, emoji).uint(4, ms)).toBytes();
    }

    /** waE2E.StickerMessage (field 26 of Message): a 512x512 WebP. */
    public static byte[] sticker(Media m) {
        Pb.Writer w = new Pb.Writer();
        w.string(1, m.url == null ? "" : m.url);
        w.bytes(2, m.sha);
        w.bytes(3, m.encSha);
        w.bytes(4, m.key);
        w.string(5, m.mime == null ? "image/webp" : m.mime);
        w.uint(6, m.height);
        w.uint(7, m.width);
        if (m.directPath != null) w.string(8, m.directPath);
        w.uint(9, m.length);
        w.uint(10, m.keyTimestamp);
        w.uint(13, m.animated ? 1 : 0);
        return new Pb.Writer().message(26, w).toBytes();
    }

    private static Media parseSticker(byte[] b) {
        List<Pb.Field> f = Pb.parse(b);
        Media m = new Media();
        m.kind = "sticker";
        byte[] t;
        if ((t = Pb.getBytes(f, 1)) != null) m.url = str(t);
        m.sha = Pb.getBytes(f, 2);
        m.encSha = Pb.getBytes(f, 3);
        m.key = Pb.getBytes(f, 4);
        m.mime = (t = Pb.getBytes(f, 5)) != null ? str(t) : "image/webp";
        m.height = (int) Pb.getUint(f, 6, 0);
        m.width = (int) Pb.getUint(f, 7, 0);
        if ((t = Pb.getBytes(f, 8)) != null) m.directPath = str(t);
        m.length = Pb.getUint(f, 9, 0);
        m.keyTimestamp = Pb.getUint(f, 10, 0);
        m.animated = Pb.getUint(f, 13, 0) != 0;
        m.thumb = Pb.getBytes(f, 16);
        return m;
    }

    /** waE2E.DocumentMessage (field 7 of Message): PDF, APK, anything. */
    public static byte[] document(Media m) {
        Pb.Writer w = new Pb.Writer();
        w.string(1, m.url == null ? "" : m.url);
        w.string(2, m.mime == null ? "application/octet-stream" : m.mime);
        if (m.fileName != null) w.string(3, m.fileName);          // title
        w.bytes(4, m.sha);
        w.uint(5, m.length);
        if (m.pageCount > 0) w.uint(6, m.pageCount);
        w.bytes(7, m.key);
        if (m.fileName != null) w.string(8, m.fileName);
        w.bytes(9, m.encSha);
        if (m.directPath != null) w.string(10, m.directPath);
        w.uint(11, m.keyTimestamp);
        if (m.thumb != null) w.bytes(16, m.thumb);
        if (m.caption != null && m.caption.length() > 0) w.string(20, m.caption);
        return new Pb.Writer().message(7, w).toBytes();
    }

    private static Media parseDocument(byte[] b) {
        List<Pb.Field> f = Pb.parse(b);
        Media m = new Media();
        m.kind = "document";
        byte[] t;
        if ((t = Pb.getBytes(f, 1)) != null) m.url = str(t);
        m.mime = (t = Pb.getBytes(f, 2)) != null ? str(t) : "application/octet-stream";
        m.sha = Pb.getBytes(f, 4);
        m.length = Pb.getUint(f, 5, 0);
        m.pageCount = (int) Pb.getUint(f, 6, 0);
        m.key = Pb.getBytes(f, 7);
        if ((t = Pb.getBytes(f, 8)) != null) m.fileName = str(t);
        else if ((t = Pb.getBytes(f, 3)) != null) m.fileName = str(t);
        m.encSha = Pb.getBytes(f, 9);
        if ((t = Pb.getBytes(f, 10)) != null) m.directPath = str(t);
        m.keyTimestamp = Pb.getUint(f, 11, 0);
        m.thumb = Pb.getBytes(f, 16);
        if ((t = Pb.getBytes(f, 20)) != null) m.caption = str(t);
        return m;
    }

    private static Media parseVideo(byte[] b) {
        List<Pb.Field> f = Pb.parse(b);
        Media m = new Media();
        m.kind = "video";
        byte[] t;
        if ((t = Pb.getBytes(f, 1)) != null) m.url = str(t);
        m.mime = (t = Pb.getBytes(f, 2)) != null ? str(t) : "video/mp4";
        m.sha = Pb.getBytes(f, 3);
        m.length = Pb.getUint(f, 4, 0);
        m.seconds = (int) Pb.getUint(f, 5, 0);
        m.key = Pb.getBytes(f, 6);
        if ((t = Pb.getBytes(f, 7)) != null) m.caption = str(t);
        m.height = (int) Pb.getUint(f, 9, 0);
        m.width = (int) Pb.getUint(f, 10, 0);
        m.encSha = Pb.getBytes(f, 11);
        if ((t = Pb.getBytes(f, 13)) != null) m.directPath = str(t);
        m.keyTimestamp = Pb.getUint(f, 14, 0);
        m.thumb = Pb.getBytes(f, 16);
        m.sidecar = Pb.getBytes(f, 18);
        return m;
    }

    private static Media parseAudio(byte[] b) {
        List<Pb.Field> f = Pb.parse(b);
        Media m = new Media();
        m.kind = "audio";
        byte[] t;
        if ((t = Pb.getBytes(f, 1)) != null) m.url = str(t);
        m.mime = (t = Pb.getBytes(f, 2)) != null ? str(t) : "audio/ogg; codecs=opus";
        m.sha = Pb.getBytes(f, 3);
        m.length = Pb.getUint(f, 4, 0);
        m.seconds = (int) Pb.getUint(f, 5, 0);
        m.ptt = Pb.getUint(f, 6, 0) != 0;
        m.key = Pb.getBytes(f, 7);
        m.encSha = Pb.getBytes(f, 8);
        if ((t = Pb.getBytes(f, 9)) != null) m.directPath = str(t);
        m.keyTimestamp = Pb.getUint(f, 10, 0);
        m.waveform = Pb.getBytes(f, 19);
        return m;
    }

    private static Media parseImage(byte[] b) {
        List<Pb.Field> f = Pb.parse(b);
        Media m = new Media();
        byte[] t;
        if ((t = Pb.getBytes(f, 1)) != null) m.url = str(t);
        if ((t = Pb.getBytes(f, 2)) != null) m.mime = str(t);
        if ((t = Pb.getBytes(f, 3)) != null) m.caption = str(t);
        m.sha = Pb.getBytes(f, 4);
        m.length = Pb.getUint(f, 5, 0);
        m.height = (int) Pb.getUint(f, 6, 0);
        m.width = (int) Pb.getUint(f, 7, 0);
        m.key = Pb.getBytes(f, 8);
        m.encSha = Pb.getBytes(f, 9);
        if ((t = Pb.getBytes(f, 11)) != null) m.directPath = str(t);
        m.keyTimestamp = Pb.getUint(f, 12, 0);
        m.thumb = Pb.getBytes(f, 16);
        return m;
    }

    public static Decoded decode(byte[] plain) {
        Decoded d = new Decoded();
        List<Pb.Field> f;
        try { f = Pb.parse(plain); } catch (RuntimeException e) { d.kind = "undecodable"; return d; }
        byte[] dsm = Pb.getBytes(f, 31);
        if (dsm != null) {
            List<Pb.Field> df = Pb.parse(dsm);
            byte[] dest = Pb.getBytes(df, 1);
            byte[] inner = Pb.getBytes(df, 2);
            Decoded x = inner == null ? new Decoded() : decode(inner);
            if (dest != null) x.deviceSentDestination = str(dest);
            return x;
        }
        byte[] conv = Pb.getBytes(f, 1);
        if (conv != null) { d.text = str(conv); d.kind = "text"; return d; }
        byte[] ext = Pb.getBytes(f, 6);
        if (ext != null) {
            byte[] t = Pb.getBytes(Pb.parse(ext), 1);
            if (t != null) { d.text = str(t); d.kind = "text"; attachContext(d, f, 6); return d; }
        }
        int[] wrappers = { 37, 55, 59 }; // wrapper messages: just look inside
        for (int i = 0; i < wrappers.length; i++) {
            byte[] w = Pb.getBytes(f, wrappers[i]);
            if (w == null) continue;
            byte[] inner = Pb.getBytes(Pb.parse(w), 1);
            if (inner == null) continue;
            return decode(inner);
        }
        // documentWithCaptionMessage (53) / documentWithCaption in other wrappers: FutureProofMessage { message = 1 }
        byte[] docCap = Pb.getBytes(f, 53);
        if (docCap != null) {
            byte[] inner = Pb.getBytes(Pb.parse(docCap), 1);
            if (inner != null) return decode(inner);
        }
        byte[] ephemeral = Pb.getBytes(f, 40);
        if (ephemeral != null) {
            byte[] inner = Pb.getBytes(Pb.parse(ephemeral), 1);
            if (inner != null) return decode(inner);
        }
        byte[] skdm = Pb.getBytes(f, 2);
        if (skdm != null) { d.skdm = skdm; d.kind = "skdm"; }
        if (Pb.getBytes(f, 46) != null) {
            d.kind = "reaction";
            try {
                List<Pb.Field> rm = Pb.parse(Pb.getBytes(f, 46));
                byte[] key = Pb.getBytes(rm, 1), text = Pb.getBytes(rm, 2);
                byte[] id = key == null ? null : Pb.getBytes(Pb.parse(key), 3);
                if (id != null) { d.reactionId = str(id); d.reactionEmoji = text == null ? "" : str(text); }
            } catch (RuntimeException ignored) { }
            return d;
        }
        if (Pb.getBytes(f, 12) != null) {
            d.kind = "protocol";
            try {
                List<Pb.Field> pm = Pb.parse(Pb.getBytes(f, 12));
                byte[] key = Pb.getBytes(pm, 1);
                if (key != null && Pb.getUint(pm, 2, 0) == 0) {     // type 0 = REVOKE
                    byte[] id = Pb.getBytes(Pb.parse(key), 3);
                    if (id != null) { d.kind = "revoke"; d.revokeId = str(id); }
                }
            } catch (RuntimeException ignored) { }
        }
        else if (Pb.getBytes(f, 3) != null) {
            d.kind = "image";
            try { d.media = parseImage(Pb.getBytes(f, 3)); } catch (RuntimeException e) { d.media = null; }
        }
        else if (Pb.getBytes(f, 9) != null) {
            d.kind = "video";
            try { d.media = parseVideo(Pb.getBytes(f, 9)); } catch (RuntimeException e) { d.media = null; }
        }
        else if (Pb.getBytes(f, 8) != null) {
            d.kind = "audio";
            try { d.media = parseAudio(Pb.getBytes(f, 8)); } catch (RuntimeException e) { d.media = null; }
        }
        else if (Pb.getBytes(f, 46) != null) d.kind = "reaction";
        else if (Pb.getBytes(f, 26) != null) {
            d.kind = "sticker";
            try { d.media = parseSticker(Pb.getBytes(f, 26)); } catch (RuntimeException e) { d.media = null; }
        }
        else if (Pb.getBytes(f, 7) != null) {
            d.kind = "document";
            try { d.media = parseDocument(Pb.getBytes(f, 7)); } catch (RuntimeException e) { d.media = null; }
        }
        int[] mediaFields = { 3, 9, 8, 7, 26 };
        for (int i = 0; i < mediaFields.length; i++) if (Pb.getBytes(f, mediaFields[i]) != null) { attachContext(d, f, mediaFields[i]); break; }
        return d;
    }

    public static byte[] pad(byte[] plain) {
        int p = Hash.random(1)[0] & 0xF;
        if (p == 0) p = 0xF;
        byte[] out = new byte[plain.length + p];
        System.arraycopy(plain, 0, out, 0, plain.length);
        for (int i = 0; i < p; i++) out[plain.length + i] = (byte) p;
        return out;
    }

    public static byte[] unpad(byte[] padded) {
        if (padded.length == 0) return padded;
        int p = padded[padded.length - 1] & 0xFF;
        if (p == 0 || p > padded.length) return padded;
        byte[] out = new byte[padded.length - p];
        System.arraycopy(padded, 0, out, 0, out.length);
        return out;
    }
}
