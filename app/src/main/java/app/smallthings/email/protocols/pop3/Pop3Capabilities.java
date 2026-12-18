package app.smallthings.email.legacy.mail.store.pop3;


final class Pop3Capabilities {
    static { app.smallthings.email.backend.MailNativeLibrary.INSTANCE.load(); }
    static native int capaV1(String line);

    final boolean cramMD5, authPlain, stls, uidl, external;
    boolean top;

    Pop3Capabilities() { this(0); }

    Pop3Capabilities(int bits) {
        cramMD5 = (bits & 1) != 0;
        authPlain = (bits & 2) != 0;
        stls = (bits & 4) != 0;
        top = (bits & 8) != 0;
        uidl = (bits & 16) != 0;
        external = (bits & 32) != 0;
    }

    @Override
    public String toString() {
        return String.format("CRAM-MD5 %b, PLAIN %b, STLS %b, TOP %b, UIDL %b, EXTERNAL %b",
             cramMD5,
             authPlain,
             stls,
             top,
             uidl,
             external);
    }
}
