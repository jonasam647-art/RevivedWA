package com.revivedwa.signal;

/** What the Signal code needs from persistent storage. Implemented over SQLite on Android. */
public interface SignalStore {
    byte[] loadSession(String address);
    void storeSession(String address, byte[] record);
    boolean containsSession(String address);
    void deleteSession(String address);

    // group sender keys, one record per "group|sender-address"
    byte[] loadSenderKey(String chainName);
    void storeSenderKey(String chainName, byte[] record);
    /** Has our sender key already been given to this device for this group? */
    boolean senderKeySent(String group, String address);
    void markSenderKeySent(String group, String address);
    /** address == null forgets every device of the group (used when the key must be handed out again). */
    void clearSenderKeySent(String group, String address);

    byte[] identityPriv();
    byte[] identityPub();
    int registrationId();

    int signedPreKeyId();
    byte[] signedPreKeyPriv(int id);   // null if unknown id

    /** @return {priv, pub} or null */
    byte[][] loadPreKey(int id);
    void removePreKey(int id);
}
