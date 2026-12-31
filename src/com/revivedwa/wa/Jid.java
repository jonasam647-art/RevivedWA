package com.revivedwa.wa;

/** A WhatsApp address: user[.agent][:device]@server. */
public final class Jid {
    public static final String DEFAULT_SERVER = "s.whatsapp.net";
    public static final String LID_SERVER = "lid";
    public static final String HOSTED_SERVER = "hosted";
    public static final String HOSTED_LID_SERVER = "hosted.lid";
    public static final Jid SERVER = new Jid("", DEFAULT_SERVER, 0, 0);

    public final String user;
    public final String server;
    public final int agent;
    public final int device;

    public Jid(String user, String server, int agent, int device) {
        this.user = user == null ? "" : user;
        this.server = server;
        this.agent = agent;
        this.device = device;
    }

    /** From the wire AD-JID triple. */
    public static Jid fromAd(String user, int agent, int device) {
        String server;
        int ag = agent;
        switch (agent) {
            case 1: server = LID_SERVER; ag = 0; break;
            case 128: server = HOSTED_SERVER; ag = 0; break;
            case 129: server = HOSTED_LID_SERVER; ag = 0; break;
            default: server = DEFAULT_SERVER; break;
        }
        return new Jid(user, server, ag, device);
    }

    /** Parse "user.agent:device@server" style text. */
    public static Jid parse(String s) {
        int at = s.indexOf('@');
        if (at < 0) return new Jid("", s, 0, 0);
        String u = s.substring(0, at);
        String server = s.substring(at + 1);
        int dev = 0, ag = 0;
        int colon = u.indexOf(':');
        if (colon >= 0) { dev = Integer.parseInt(u.substring(colon + 1)); u = u.substring(0, colon); }
        int dot = u.indexOf('.');
        if (dot >= 0) { ag = Integer.parseInt(u.substring(dot + 1)); u = u.substring(0, dot); }
        return new Jid(u, server, ag, dev);
    }

    public boolean isAd() {
        return (device > 0 && (DEFAULT_SERVER.equals(server) || LID_SERVER.equals(server)))
                || HOSTED_SERVER.equals(server) || HOSTED_LID_SERVER.equals(server);
    }

    public int wireAgent() {
        if (LID_SERVER.equals(server)) return 1;
        if (HOSTED_SERVER.equals(server)) return 128;
        if (HOSTED_LID_SERVER.equals(server)) return 129;
        return agent;
    }

    public Jid withoutDevice() { return new Jid(user, server, agent, 0); }

    public String toString() {
        if (user.length() == 0) return server;
        StringBuilder sb = new StringBuilder(user);
        if (agent > 0) sb.append('.').append(agent);
        if (device > 0) sb.append(':').append(device);
        return sb.append('@').append(server).toString();
    }

    public boolean equals(Object o) {
        return o instanceof Jid && toString().equals(o.toString());
    }

    public int hashCode() { return toString().hashCode(); }
}
