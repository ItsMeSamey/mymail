package app.smallthings.email.legacy.mail;


public class LegacyMailLib {
    private static DebugStatus debugStatus = new DefaultDebugStatus();

    private LegacyMailLib() {
    }

    public static final int PUSH_WAKE_LOCK_TIMEOUT = 60000;
    public static final String IDENTITY_HEADER = "X-K9mail-Identity";
    public static final String CHAT_HEADER = "Chat-Version";

    /**
     * Should Email log diagnostic events for
     * SMTP servers?
     */
    public static boolean DEBUG_PROTOCOL_SMTP = true;

    /**
     * Should Email log diagnostic events for
     * IMAP servers?
     */
    public static boolean DEBUG_PROTOCOL_IMAP = true;

    /**
     * Should Email log diagnostic events for
     * POP3 servers?
     */
    public static boolean DEBUG_PROTOCOL_POP3 = true;

    public static boolean isDebug() {
        return debugStatus.enabled();
    }

    public static void setDebug(boolean b) {
        if (debugStatus instanceof WritableDebugStatus) {
            ((WritableDebugStatus) debugStatus).setEnabled(b);
        }
    }

    public interface DebugStatus {
        boolean enabled();
    }

    public static void setDebugStatus(DebugStatus status) {
        if (status == null) {
            throw new IllegalArgumentException("status cannot be null");
        }
        debugStatus = status;
    }

    private interface WritableDebugStatus extends DebugStatus {
        void setEnabled(boolean enabled);
    }

    private static class DefaultDebugStatus implements WritableDebugStatus {
        private boolean enabled;

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
