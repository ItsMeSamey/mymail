package app.smallthings.email.legacy.mailstore.util;


import java.io.File;
import java.io.IOException;


public interface FileFactory {
    /** Returns a newly created empty file, or a new path the caller can create, owned by this operation. */
    File createFile() throws IOException;
}
