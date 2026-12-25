package app.smallthings.email.legacy.ui.message;

import app.smallthings.email.backend.MailNativeLibrary;

/** Scalar ABI for the retained message pipeline. No object or credential crosses JNI. */
public final class ReaderLoad {
    private ReaderLoad() {}
    static { MailNativeLibrary.INSTANCE.load(); }

    public static final int SELECTED = 1, METADATA = 2, COMPLETE = 4, HTML_ONLY = 8, RETIRED = 16;

    public static final int SELECT = 0, BEGIN = 1, BEGIN_METADATA = 2, FORMAT = 3, RETRY_SOURCE = 4,
            RETRY_DECODER = 5, RETIRE = 6, LOCAL_RESULT = 7, FULL = 8, BODY = 9, PROVIDER = 10,
            FETCH = 11, DECODE_RESULT = 12, SUBJECT = 13, PREPARE = 14, REFRESH = 15,
            CRYPTO_RESTART = 16, DESTROY = 17, CONFIG_CHANGE = 18, CRYPTO_FAILURE = 19,
            LOCAL_START = 20, DECODER_START = 21;

    public static final int IGNORE = 0, LOAD = 1, FAILED = 2, DELIVER = 3, PROBE_PARTIAL = 4,
            DOWNLOAD_FULL = 5, DOWNLOAD_PARTIAL = 6, METADATA_FULL = 7, METADATA_PARTIAL = 8,
            RESOLVE_PROVIDER = 9, DECODE = 10, PROCESS_CRYPTO = 11, PROBE_DECODER = 12,
            RETRY = 13, NOT_FOUND = 14, NETWORK_ERROR = 15, CACHE_SUBJECT = 16, DECODE_FAILED = 17,
            PREPARED = 18;

    public static final int DESTROY_LOCAL = 1, DESTROY_DECODER = 2, CLEAR_CRYPTO = 3, CANCEL_CRYPTO = 4,
            DETACH_CRYPTO = 5, FORGET_CRYPTO = 6, FORGET_ANNOTATIONS = 7, RELEASE = 8, REUSE_LOCAL = 9,
            REPLACE_LOCAL = 10, REUSE_DECODER = 11, REPLACE_DECODER = 12, RESOLVE = 13, REPORT_CRYPTO_FAILURE = 14,
            DESTROY_OWNER = 15, RELOAD_LOCAL = 16;

    public static native long transition(int state, int event, boolean a, boolean b, boolean c);

    static final int QUERY_MASK = 3, NORMAL = 0, HEADER = 1, DRAFT = 2, READER = 3,
            DRAFT_OWNER = 4, SELECTED_OWNER = 8;
    static final int HOLD = 0, FORCE = 1, TRY_INITIAL = 2;
    static final int ACTIVATE_LOCAL = 22, FORCE_LOCAL = 23, CANCEL_LOCAL = 24, LOCAL_FAILURE = 25;
    static final int MARK_FORCE = 3, CANCELED = 4;

    static native int readPlan(boolean metadata, boolean draft, boolean selected);
    static native int start(boolean changed, boolean cached, boolean requested);
    static native boolean decoderMatches(boolean source, boolean annotations, boolean needPlain,
            boolean includesPlain, boolean formatted);
}
