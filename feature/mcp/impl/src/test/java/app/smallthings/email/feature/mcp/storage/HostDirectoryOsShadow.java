package app.smallthings.email.feature.mcp.storage;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.IdentityHashMap;
import java.util.Map;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;

/**
 * Host-only adapter for the directory descriptor operations used by DurableJsonFile.
 * Robolectric 4.17 ShadowLinux uses RandomAccessFile for open (which rejects directories)
 * and stat(null) for fstat. These fixtures instead use real host channels and force(true).
 * This is not evidence for Android's native Os implementation or power-loss durability.
 */
@Implements(Os.class)
public final class HostDirectoryOsShadow {
    private static final Map<FileDescriptor, Descriptor> descriptors = new IdentityHashMap<>();
    private static int successfulSyncs;
    private static boolean failSync;

    private static final class Descriptor {
        final FileChannel channel;
        final int mode;

        Descriptor(FileChannel channel, int mode) {
            this.channel = channel;
            this.mode = mode;
        }
    }

    @Implementation
    protected static synchronized FileDescriptor open(String path, int flags, int mode) throws ErrnoException {
        if (flags != (OsConstants.O_RDONLY | OsConstants.O_CLOEXEC) || mode != 0) {
            throw new ErrnoException("open", OsConstants.EINVAL);
        }
        FileChannel channel = null;
        try {
            Path target = Path.of(path);
            int actualMode = ((Number) Files.getAttribute(target, "unix:mode")).intValue();
            channel = FileChannel.open(target, StandardOpenOption.READ);
            FileDescriptor descriptor = new FileDescriptor();
            descriptors.put(descriptor, new Descriptor(channel, actualMode));
            return descriptor;
        } catch (IOException | RuntimeException failure) {
            if (channel != null) {
                try { channel.close(); } catch (IOException ignored) { }
            }
            throw new ErrnoException("open", OsConstants.EIO, failure);
        }
    }

    @Implementation
    protected static synchronized StructStat fstat(FileDescriptor descriptor) throws ErrnoException {
        Descriptor entry = requireDescriptor(descriptor, "fstat");
        return new StructStat(0, 0, entry.mode, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    @Implementation
    protected static synchronized void fsync(FileDescriptor descriptor) throws ErrnoException {
        Descriptor entry = requireDescriptor(descriptor, "fsync");
        if (failSync) throw new ErrnoException("fsync", OsConstants.EIO);
        try {
            entry.channel.force(true);
            successfulSyncs++;
        } catch (IOException failure) {
            throw new ErrnoException("fsync", OsConstants.EIO, failure);
        }
    }

    @Implementation
    protected static synchronized void close(FileDescriptor descriptor) throws ErrnoException {
        Descriptor entry = requireDescriptor(descriptor, "close");
        descriptors.remove(descriptor);
        try {
            entry.channel.close();
        } catch (IOException failure) {
            throw new ErrnoException("close", OsConstants.EIO, failure);
        }
    }

    private static Descriptor requireDescriptor(FileDescriptor descriptor, String operation) throws ErrnoException {
        Descriptor entry = descriptors.get(descriptor);
        if (entry == null || !entry.channel.isOpen()) throw new ErrnoException(operation, OsConstants.EBADF);
        return entry;
    }

    public static synchronized int successfulSyncCount() { return successfulSyncs; }
    public static synchronized int openDescriptorCount() { return descriptors.size(); }
    public static synchronized void failDirectorySync(boolean fail) { failSync = fail; }

    @Resetter
    public static synchronized void reset() {
        for (Descriptor entry : descriptors.values()) {
            try { entry.channel.close(); } catch (IOException ignored) { }
        }
        descriptors.clear();
        successfulSyncs = 0;
        failSync = false;
    }
}
