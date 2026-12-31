package com.revivedwa.wa;

import com.revivedwa.crypto.Hash;
import com.revivedwa.proto.Pb;

/** Builds the ClientPayload / DeviceProps protobufs sent at the end of the Noise handshake. */
public final class ClientPayloads {
    private ClientPayloads() {}

    public static final String DEVICE_OS = "RevivedWA";

    static Pb.Writer userAgent(int[] v) {
        return new Pb.Writer()
                .uint(1, 14) // platform WEB
                .message(2, new Pb.Writer().uint(1, v[0]).uint(2, v[1]).uint(3, v[2]))
                .string(3, "000").string(4, "000").string(5, "0.1").string(6, "")
                .string(7, "Desktop").string(8, "0.1")
                .uint(10, 0) // release channel
                .string(11, "en").string(12, "US");
    }

    public static byte[] deviceProps() {
        Pb.Writer hist = new Pb.Writer()
                .uint(3, 10240).bool(4, true).bool(6, true).bool(7, true).bool(8, true).bool(9, true)
                .bool(10, true).bool(11, true).bool(12, true).bool(14, true).bool(15, true)
                .uint(19, 60).bool(21, true).bool(22, true);
        return new Pb.Writer()
                .string(1, DEVICE_OS)
                .message(2, new Pb.Writer().uint(1, 0).uint(2, 1).uint(3, 0))
                .uint(3, 0)
                .bool(4, false)
                .message(5, hist)
                .toBytes();
    }

    private static byte[] be32(int v) { return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v }; }

    public static byte[] registration(DeviceStore d, int[] version) {
        byte[] buildHash = Hash.md5((version[0] + "." + version[1] + "." + version[2]).getBytes());
        byte[] keyId = be32(d.spkId);
        byte[] keyId3 = new byte[] { keyId[1], keyId[2], keyId[3] };
        Pb.Writer pairing = new Pb.Writer()
                .bytes(1, be32(d.regId))
                .bytes(2, new byte[] { 5 })
                .bytes(3, d.identityPub)
                .bytes(4, keyId3)
                .bytes(5, d.spkPub)
                .bytes(6, d.spkSig)
                .bytes(7, buildHash)
                .bytes(8, deviceProps());
        return new Pb.Writer()
                .bool(3, false)
                .message(5, userAgent(version))
                .message(6, new Pb.Writer().uint(4, 0))
                .uint(12, 1).uint(13, 1)
                .message(19, pairing)
                .bool(33, false)
                .toBytes();
    }

    public static byte[] login(DeviceStore d, int[] version) {
        Jid j = Jid.parse(d.jid);
        return new Pb.Writer()
                .uint(1, Long.parseLong(j.user))
                .bool(3, true)
                .message(5, userAgent(version))
                .message(6, new Pb.Writer().uint(4, 0))
                .uint(12, 1).uint(13, 1)
                .uint(18, j.device)
                .uint(24, 1)
                .bool(33, true)
                .bool(41, true)
                .toBytes();
    }
}
