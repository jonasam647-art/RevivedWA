package com.revivedwa.wa;

/** Metadata of an image or audio attachment (the fields of waE2E.ImageMessage / AudioMessage we use). */
public final class Media {
    /** "image", "audio", "video", "document" or "sticker". */
    public String kind = "image";
    public String mime = "image/jpeg";
    public int seconds;
    /** Audio: a voice note (push-to-talk) rather than an audio file. */
    public boolean ptt;
    public byte[] waveform;
    /** Video: streaming sidecar (per-chunk MACs) that official WhatsApp apps expect. */
    public byte[] sidecar;
    public String caption = "";
    /** Document: the original file name (what the person sees and what the file is saved as). */
    public String fileName;
    /** Document: page count if known (0 = unknown). */
    public int pageCount;
    public String url, directPath;
    public byte[] key, sha, encSha, thumb;
    public long length;
    public int width, height;
    public long keyTimestamp;
    /** Sticker: an animated one (we only show its first picture). */
    public boolean animated;
    /** Decrypted copy on this phone, or null while not downloaded. */
    public String localPath;
}
