package com.revivedwa.wa;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One element of WhatsApp's binary XML. content is null, byte[], String, or List&lt;Node&gt;. */
public final class Node {
    public final String tag;
    public final Map<String, Object> attrs = new LinkedHashMap<String, Object>();
    public Object content;

    public Node(String tag) { this.tag = tag; }

    public Node attr(String k, Object v) { attrs.put(k, v); return this; }
    public Node content(Object c) { this.content = c; return this; }

    public Node child(Node n) {
        if (!(content instanceof List)) content = new ArrayList<Node>();
        @SuppressWarnings("unchecked") List<Node> l = (List<Node>) content;
        l.add(n);
        return this;
    }

    @SuppressWarnings("unchecked")
    public List<Node> children() {
        if (content instanceof List) return (List<Node>) content;
        return new ArrayList<Node>();
    }

    public Node child(String t) {
        for (Node n : children()) if (n.tag.equals(t)) return n;
        return null;
    }

    public String str(String k) {
        Object v = attrs.get(k);
        return v == null ? null : v.toString();
    }

    public Jid jid(String k) {
        Object v = attrs.get(k);
        if (v instanceof Jid) return (Jid) v;
        if (v == null) return null;
        return Jid.parse(v.toString());
    }

    public byte[] bytes() {
        if (content instanceof byte[]) return (byte[]) content;
        if (content instanceof String) {
            try { return ((String) content).getBytes("UTF-8"); } catch (Exception e) { return null; }
        }
        return null;
    }

    /** Compact one-line description for logs (never prints binary content). */
    public String summary() {
        StringBuilder sb = new StringBuilder("<").append(tag);
        for (Map.Entry<String, Object> e : attrs.entrySet()) {
            sb.append(' ').append(e.getKey()).append("=\"").append(e.getValue()).append('"');
        }
        if (content == null) return sb.append("/>").toString();
        sb.append('>');
        if (content instanceof byte[]) sb.append('[').append(((byte[]) content).length).append(" bytes]");
        else if (content instanceof String) sb.append(content);
        else for (Node n : children()) sb.append(n.summary());
        return sb.append("</").append(tag).append('>').toString();
    }
}
