import com.revivedwa.crypto.Hash;
import com.revivedwa.wa.*;
import java.io.IOException;
import java.util.*;

/**
 * Group messaging end to end without a network: three Messenger instances (me, Alice, Bob) wired through a fake
 * server that answers group info / device / prekey queries and fans group messages out like WhatsApp does.
 */
public class TestGroup {
    static final String GROUP = "120363000000000001@g.us";
    static final Map<String, Peer> peers = new LinkedHashMap<String, Peer>();   // by LID user
    static int fails = 0;
    static int nextPre = 0;
    static Node lastPictureRequest;
    static String pictureAnswer;
    static final List<String> log = new ArrayList<String>();

    static void check(boolean ok, String msg) { System.out.println((ok ? "ok   " : "FAIL ") + msg); if (!ok) fails++; }

    static final class Peer {
        String name, lidUser, pnUser;
        int device;
        DeviceStore st;
        MemoryMessageStore ms;
        Messenger m;
        final List<String> sentSummaries = new ArrayList<String>();
        final List<Node> sentNodes = new ArrayList<Node>();
        String lidFull() { return lidUser + (device > 0 ? ":" + device : "") + "@lid"; }
    }

    static Peer make(String name, String lid, String pn, int device) {
        final Peer p = new Peer();
        p.name = name; p.lidUser = lid; p.pnUser = pn; p.device = device;
        p.st = DeviceStore.generate();
        p.st.jid = pn + (device > 0 ? ":" + device : "") + "@s.whatsapp.net";
        p.st.lid = p.lidFull();
        p.st.platform = "android";
        p.st.accDetails = Hash.random(20); p.st.accSig = Hash.random(64); p.st.accSigKey = Hash.random(32); p.st.devSig = Hash.random(64);
        p.ms = new MemoryMessageStore(p.st);
        byte[] pkPriv = com.revivedwa.crypto.Curve25519.clamp(Hash.random(32));
        p.ms.prekeys.put(5, new byte[][] { pkPriv, com.revivedwa.crypto.Curve25519.publicKey(pkPriv) });
        p.m = new Messenger(new Router(p), p.st, p.ms, new Messenger.Events() {
            public void onMessage(MessageStore.Msg m, boolean incoming) { }
            public void onStatus(String id, int s) { }
            public void onProgress(String id, int pct) { }
        }, new Config());
        peers.put(lid, p);
        return p;
    }

    static Node groupNode() {
        Node g = new Node("group").attr("id", GROUP.substring(0, GROUP.indexOf('@'))).attr("subject", "Test Group")
                .attr("addressing_mode", "lid").attr("creation", "1700000000");
        for (Peer p : peers.values()) g.child(new Node("participant").attr("jid", p.lidUser + "@lid").attr("phone_number", p.pnUser + "@s.whatsapp.net"));
        return g;
    }

    static final class Router implements Messenger.Link {
        final Peer self;
        Router(Peer self) { this.self = self; }
        public void send(Node n) { self.sentNodes.add(n); }
        public Node request(Node n, long timeout) throws IOException {
            String tag = n.tag, xmlns = n.str("xmlns");
            Node res = new Node("iq").attr("type", "result").attr("id", n.str("id"));
            if (tag.equals("iq") && "w:g2".equals(xmlns)) {
                if (n.child("query") != null) return res.child(groupNode());
                return res.child(new Node("groups").child(groupNode()));
            }
            if (tag.equals("iq") && "usync".equals(xmlns)) {
                List<Node> lst = new ArrayList<Node>();
                for (Node u : n.child("usync").child("list").children()) {
                    Jid j = u.jid("jid");
                    lst.add(new Node("user").attr("jid", j).child(new Node("devices").child(new Node("device-list").child(new Node("device").attr("id", String.valueOf(peers.get(j.user).device))))));
                }
                return res.child(new Node("usync").child(new Node("list").content(lst)));
            }
            if (tag.equals("iq") && "encrypt".equals(xmlns)) {
                List<Node> out = new ArrayList<Node>();
                for (Node u : n.child("key").children()) {
                    Jid j = u.jid("jid");
                    Peer t = peers.get(j.user);
                    // the server hands out a fresh one-time prekey every time
                    int pid = 100 + (nextPre++);
                    byte[] ppriv = com.revivedwa.crypto.Curve25519.clamp(Hash.random(32));
                    byte[] ppub = com.revivedwa.crypto.Curve25519.publicKey(ppriv);
                    t.ms.prekeys.put(pid, new byte[][] { ppriv, ppub });
                    out.add(new Node("user").attr("jid", j)
                            .child(new Node("registration").content(be(t.st.regId)))
                            .child(new Node("identity").content(t.st.identityPub))
                            .child(new Node("key").child(new Node("id").content(be3(pid))).child(new Node("value").content(ppub)))
                            .child(new Node("skey").child(new Node("id").content(be3(t.st.spkId))).child(new Node("value").content(t.st.spkPub)).child(new Node("signature").content(t.st.spkSig))));
                }
                return res.child(new Node("list").content(out));
            }
            if (tag.equals("iq") && "w:profile:picture".equals(xmlns)) {
                lastPictureRequest = n;
                String code = pictureAnswer;
                if (code == null) return res.child(new Node("picture").attr("id", "99").attr("url", "https://pps.whatsapp.net/x"));
                return new Node("iq").attr("type", "error").attr("id", n.str("id")).child(new Node("error").attr("code", code));
            }
            if (tag.equals("message")) {
                self.sentSummaries.add(n.summary());
                deliver(self, n);
                return new Node("ack").attr("class", "message").attr("id", n.str("id")).attr("t", String.valueOf(System.currentTimeMillis() / 1000));
            }
            throw new IOException("fake server: unexpected " + n.summary());
        }
    }

    static byte[] be(int v) { return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v }; }
    static byte[] be3(int v) { return new byte[] { (byte) (v >>> 16), (byte) (v >>> 8), (byte) v }; }

    /** What the server does with a group message: every other member gets the skmsg, plus the pairwise key message if one was addressed to them. */
    static void deliver(Peer sender, Node msg) throws IOException {
        Node skmsg = null;
        for (Node c : msg.children()) if (c.tag.equals("enc") && "skmsg".equals(c.str("type"))) skmsg = c;
        if (skmsg == null) {                       // one-to-one: hand each addressed peer its own copy
            Node direct = msg.child("participants");
            if (direct == null) throw new IOException("message without recipients");
            for (Node to : direct.children()) {
                Peer p = peers.get(to.jid("jid").user);
                if (p == null || p == sender) continue;
                Node st = new Node("message").attr("from", Jid.parse(sender.lidFull())).attr("id", msg.str("id"))
                        .attr("t", String.valueOf(System.currentTimeMillis() / 1000)).attr("notify", sender.name).attr("type", msg.str("type"));
                if (msg.str("edit") != null) st.attr("edit", msg.str("edit"));
                st.child(to.child("enc"));
                p.m.handleMessage(st);
            }
            return;
        }
        Map<String, Node> pairwise = new HashMap<String, Node>();
        Node parts = msg.child("participants");
        if (parts != null) for (Node to : parts.children()) pairwise.put(to.jid("jid").user, to.child("enc"));
        for (Peer p : peers.values()) {
            if (p == sender) continue;
            Node st = new Node("message").attr("from", Jid.parse(GROUP)).attr("participant", Jid.parse(sender.lidFull()))
                    .attr("id", msg.str("id")).attr("t", String.valueOf(System.currentTimeMillis() / 1000)).attr("notify", sender.name)
                    .attr("type", msg.str("type")).attr("participant_pn", Jid.parse(sender.pnUser + "@s.whatsapp.net"));
            if (msg.str("edit") != null) st.attr("edit", msg.str("edit"));
            Node pw = pairwise.get(p.lidUser);
            if (pw != null) st.child(pw);
            st.child(skmsg);
            p.m.handleMessage(st);
        }
    }

    public static void main(String[] a) throws Exception {
        Peer me = make("Me", "99887766", "15551234567", 7);
        Peer alice = make("Alice", "222222", "15550002222", 0);
        Peer bob = make("Bob", "333333", "15550003333", 0);

        me.m.listGroups();
        check(me.ms.findGroup(GROUP) != null && "Test Group".equals(me.ms.findGroup(GROUP).subject), "group list stores the group name");
        check(me.ms.findGroup(GROUP).members.size() == 3 && me.ms.findGroup(GROUP).lidMode, "group has 3 members, LID addressing");
        check(me.ms.chats.contains(GROUP), "group appears as a chat");

        // 1. Alice writes first: her stanza carries the key (pairwise) and the message (skmsg)
        alice.m.sendText(GROUP, "hi everyone, Alice here");
        MessageStore.Msg got = me.ms.findMessage(lastId(alice));
        check(got != null && "hi everyone, Alice here".equals(got.text), "I decrypt Alice's first group message");
        check(got != null && GROUP.equals(got.chat) && got.sender.startsWith("222222"), "message is in the group chat, sender is Alice: " + (got == null ? null : got.chat + " / " + got.sender));
        check(got != null && !got.fromMe && "text".equals(got.kind), "marked as incoming text");
        MessageStore.Msg gb = bob.ms.findMessage(lastId(alice));
        check(gb != null && "hi everyone, Alice here".equals(gb.text), "Bob decrypts it too");
        check("Alice".equals(me.ms.contactNameOf("222222@lid")), "Alice's push name is remembered under her own address");
        String s1 = alice.sentSummaries.get(0);
        check(s1.contains("phash=\"2:") && s1.contains("<participants>") && s1.contains("type=\"skmsg\""), "Alice's stanza has phash, participants and skmsg");

        // 2. a second message from Alice needs no new key
        alice.m.sendText(GROUP, "second from Alice");
        String s2 = alice.sentSummaries.get(1);
        check(!s2.contains("<participants>"), "second message does not resend the group key");
        MessageStore.Msg g2 = me.ms.findMessage(lastId(alice));
        check(g2 != null && "second from Alice".equals(g2.text), "I decrypt it with the stored sender key");

        // 3. I answer
        me.m.sendText(GROUP, "hello group, this is me");
        String m1 = me.sentSummaries.get(0);
        check(m1.contains("type=\"skmsg\"") && m1.contains("phash=\"2:") && m1.contains("to=\"" + GROUP + "\""), "my stanza: " + clip(m1));
        check(m1.indexOf("<to jid=\"222222@lid\">") > 0 && m1.indexOf("<to jid=\"333333@lid\">") > 0, "group key addressed to Alice and Bob");
        MessageStore.Msg ra = alice.ms.findMessage(lastId(me)), rb = bob.ms.findMessage(lastId(me));
        check(ra != null && "hello group, this is me".equals(ra.text) && ra.sender.startsWith("99887766"), "Alice decrypts my message");
        check(rb != null && "hello group, this is me".equals(rb.text), "Bob decrypts my message");
        check(me.ms.findMessage(lastId(me)).status == 1, "my message is marked sent");

        me.m.sendText(GROUP, "and another one");
        String m2 = me.sentSummaries.get(1);
        check(!m2.contains("<participants>"), "my second message reuses the delivered group key");
        MessageStore.Msg ra2 = alice.ms.findMessage(lastId(me));
        check(ra2 != null && "and another one".equals(ra2.text), "Alice decrypts my second message");

        // 4. the member list hash is the documented one
        List<Jid> devs = new ArrayList<Jid>();
        devs.add(new Jid("99887766", "lid", 0, 7)); devs.add(new Jid("222222", "lid", 0, 0)); devs.add(new Jid("333333", "lid", 0, 0));
        String expect = expectedPhash(new String[] { "99887766.0:7@lid", "222222.0:0@lid", "333333.0:0@lid" });
        check(m1.contains("phash=\"" + expect + "\""), "phash matches the documented algorithm: " + expect);

        // 5. a member who joins later gets the key on the next message
        Peer carol = make("Carol", "444444", "15550004444", 0);
        me.m.fetchGroup(GROUP);   // member list refresh (as after a w:gp2 notification)
        me.ms.clearSenderKeySent(GROUP, null);
        me.m.sendText(GROUP, "welcome Carol");
        MessageStore.Msg rc = carol.ms.findMessage(lastId(me));
        check(rc != null && "welcome Carol".equals(rc.text), "new member Carol can read the message after the key is handed out");

        // 6. read receipts: opening the group tells every sender
        String aliceMsg = lastId(alice);
        me.sentNodes.clear();
        me.m.markRead(GROUP);
        Node rr = null;
        for (Node n : me.sentNodes) if (n.tag.equals("receipt") && "read".equals(n.str("type"))) rr = n;
        check(rr != null && rr.str("to").equals(GROUP) && rr.str("participant").startsWith("222222") && rr.str("t") != null, "read receipt goes to the group with the author as participant: " + (rr == null ? null : rr.summary()));
        List<String> rids = new ArrayList<String>();
        if (rr != null) { rids.add(rr.str("id")); if (rr.child("list") != null) for (Node it : rr.child("list").children()) rids.add(it.str("id")); }
        check(rids.size() == 2 && rids.contains(lastIdFrom(me, "222222", "second from Alice")), "both of Alice's messages are in that one receipt: " + rids);
        me.sentNodes.clear();
        me.m.markRead(GROUP);
        check(me.sentNodes.isEmpty(), "nothing is sent twice");

        // 7. replies
        me.m.sendText(GROUP, "this answers you", aliceMsg);
        String rmid = lastId(me);
        MessageStore.Msg sent = me.ms.findMessage(rmid);
        check(sent.replyId.equals(aliceMsg) && sent.replyText.equals("second from Alice"), "my reply remembers what it answers: " + sent.replyText);
        MessageStore.Msg gotA = alice.ms.findMessage(rmid);
        check(gotA != null && "this answers you".equals(gotA.text) && aliceMsg.equals(gotA.replyId) && "second from Alice".equals(gotA.replyText), "Alice sees my reply with the quoted text");
        check(gotA != null && "me".equals(gotA.replySender), "Alice sees that the quoted message was hers (own jid becomes 'me')");
        MessageStore.Msg gotB = bob.ms.findMessage(rmid);
        check(gotB != null && aliceMsg.equals(gotB.replyId) && gotB.replySender != null && gotB.replySender.startsWith("222222"), "Bob sees it was a reply to Alice: " + (gotB == null ? null : gotB.replySender));

        // 8. delete for everyone
        String err = alice.m.revoke(GROUP, aliceMsg);
        check(err == null, "delete for everyone is accepted: " + err);
        String revStanza = alice.sentSummaries.get(alice.sentSummaries.size() - 1);
        check(revStanza.contains("edit=\"7\"") && revStanza.contains("type=\"text\""), "the revoke stanza carries edit=7: " + clip(revStanza));
        check("deleted".equals(me.ms.findMessage(aliceMsg).kind) && "".equals(me.ms.findMessage(aliceMsg).text), "my copy of Alice's message shows as deleted");
        check("deleted".equals(bob.ms.findMessage(aliceMsg).kind), "Bob's copy too");
        check("deleted".equals(alice.ms.findMessage(aliceMsg).kind), "and Alice's own copy");
        check(me.ms.findMessage(rmid) != null && "this answers you".equals(me.ms.findMessage(rmid).text), "other messages are untouched");
        check(me.m.revoke(GROUP, rmid) == null && "deleted".equals(alice.ms.findMessage(rmid).kind), "I can delete my own message for everyone too (Alice sees it deleted)");
        check(me.m.revoke(GROUP, aliceMsg) != null, "I can't delete someone else's message for everyone");

        // 9. profile pictures
        pictureAnswer = "404";
        Messenger.PicResult pr = me.m.fetchProfilePicture("222222@lid", null, new java.io.File("/tmp/pic_test.jpg"));
        Node pq = lastPictureRequest;
        check(pr.status == Messenger.PicResult.NONE, "a contact without a picture answers NONE");
        check(pq.str("to").equals("s.whatsapp.net") && "get".equals(pq.str("type")) && pq.str("target").equals("15550002222@s.whatsapp.net"), "request goes to the server for the phone-number form of the contact: " + clip(pq.summary()));
        check("preview".equals(pq.child("picture").str("type")) && "url".equals(pq.child("picture").str("query")) && pq.child("picture").child("tctoken") == null, "asks for the small preview picture by url, no token yet");
        pictureAnswer = "401";
        check(me.m.fetchProfilePicture("222222@lid", "5", new java.io.File("/tmp/pic_test.jpg")).status == Messenger.PicResult.DENIED, "not allowed to see it -> DENIED");
        check("5".equals(lastPictureRequest.child("picture").str("id")), "the id of the picture we already have is sent along");
        Node tn = new Node("notification").attr("type", "privacy_token").attr("from", Jid.parse("222222@lid")).attr("id", "n1").attr("t", "1")
                .child(new Node("tokens").child(new Node("token").attr("type", "trusted_contact").attr("t", "1").content(new byte[] { 1, 2, 3, 4 })));
        me.m.handleNotification(tn);
        pictureAnswer = "404";
        me.m.fetchProfilePicture("222222@lid", null, new java.io.File("/tmp/pic_test.jpg"));
        Node tc = lastPictureRequest.child("picture").child("tctoken");
        check(tc != null && java.util.Arrays.equals(tc.bytes(), new byte[] { 1, 2, 3, 4 }), "a privacy token we were given is sent back with the request");
        pictureAnswer = "400";
        boolean threw = false;
        try { me.m.fetchProfilePicture("222222@lid", null, new java.io.File("/tmp/pic_test.jpg")); } catch (java.io.IOException e) { threw = true; }
        check(threw, "other errors are reported as failures (so they are retried later)");

        // ---- reactions
        alice.m.sendText(GROUP, "react to me");
        String rx = lastId(alice);
        int before = alice.ms.msgs.size();
        check(me.m.react(GROUP, rx, "\uD83D\uDC4D") == null, "I can react to Alice's group message");
        check(alice.ms.reactions.size() == 1 && alice.ms.reactions.values().contains("\uD83D\uDC4D"), "Alice receives the reaction: " + alice.ms.reactions.keySet());
        check(alice.ms.msgs.size() == before, "a reaction does not appear as a new message for her");
        check(me.ms.reactions.containsKey(rx + "|me"), "my own reaction is stored");
        check(alice.m.react(GROUP, rx, "\u2764\uFE0F") == null && me.ms.reactions.size() == 2, "Alice reacts to her own message and I see both: " + me.ms.reactions.keySet());
        check(me.m.react(GROUP, rx, "") == null, "I can remove my reaction");
        check(alice.ms.reactions.size() == 1 && !me.ms.reactions.containsKey(rx + "|me"), "the removal reaches Alice: " + alice.ms.reactions.keySet());
        check(me.m.react(GROUP, "nope", "\uD83D\uDC4D") != null, "reacting to an unknown message fails cleanly");

        // ---- reactions in a one-to-one chat
        alice.ms.reactions.clear(); me.ms.reactions.clear();
        me.m.sendText("222222@lid", "one to one");
        String one = lastId(me);
        check(alice.ms.findMessage(one) != null, "Alice gets the one-to-one message");
        check(me.m.react("222222@lid", one, "\uD83D\uDE02") == null && alice.ms.reactions.values().contains("\uD83D\uDE02"), "a one-to-one reaction arrives: " + alice.ms.reactions.keySet());
        check(me.m.react("222222@lid", one, "") == null && alice.ms.reactions.isEmpty(), "a one-to-one removal arrives");

        System.out.println("FAILURES: " + fails);
    }

    static String lastIdFrom(Peer reader, String senderUser, String text) {
        for (MessageStore.Msg m : reader.ms.msgs.values()) if (m.sender != null && m.sender.startsWith(senderUser) && text.equals(m.text)) return m.id;
        return null;
    }

    static String clip(String s) { return s.length() > 260 ? s.substring(0, 260) + "..." : s; }

    static String expectedPhash(String[] ad) throws Exception {
        Arrays.sort(ad);
        StringBuilder sb = new StringBuilder();
        for (String s : ad) sb.append(s);
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes("UTF-8"));
        byte[] six = Arrays.copyOf(h, 6);
        return "2:" + Hash.base64(six).replace("=", "");
    }

    /** id of the newest message that peer sent (from its own store). */
    static String lastId(Peer p) {
        String id = null;
        for (MessageStore.Msg m : p.ms.msgs.values()) if (m.fromMe) id = m.id;
        return id;
    }
}
