package com.revivedwa.signal;

public class SignalException extends Exception {
    public final boolean duplicate;
    public final boolean noSession;
    public SignalException(String m) { this(m, false, false); }
    public SignalException(String m, boolean duplicate, boolean noSession) { super(m); this.duplicate = duplicate; this.noSession = noSession; }
}
