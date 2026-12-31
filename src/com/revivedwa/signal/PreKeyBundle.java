package com.revivedwa.signal;

/** A remote device's published keys, fetched from the server. */
public final class PreKeyBundle {
    public int registrationId;
    public byte[] identity;        // 32 bytes
    public int signedPreKeyId;
    public byte[] signedPreKey;    // 32 bytes
    public byte[] signedPreKeySig; // 64 bytes
    public int preKeyId = -1;      // -1 if none
    public byte[] preKey;          // 32 bytes or null
}
