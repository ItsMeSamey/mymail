package app.smallthings.email.legacy.mailstore;


import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mailstore.util.FileFactory;
import org.apache.commons.io.IOUtils;

public class MimePartStreamParser {

    public static MimeBodyPart parse(FileFactory fileFactory, InputStream inputStream)
            throws MessagingException, IOException {
        // Track only new spills until the complete tree has been published.
        // Subsequent on-demand materialization belongs to DeferredFileBody.
        class Staging implements FileFactory {
            List<File> files = new ArrayList<>();

            @Override public File createFile() throws IOException {
                File file = fileFactory.createFile();
                if (files != null) files.add(file);
                return file;
            }
        }

        Staging staging = new Staging();
        try {
            MimeBodyPart root = MimeMessage.parseAttachmentPart(inputStream, (encoding, type, input) -> {
                DeferredFileBody body = new DeferredFileBody(staging, encoding);
                try (OutputStream output = body.getOutputStream()) {
                    IOUtils.copy(input, output);
                }
                return body;
            });
            staging.files = null;
            return root;
        } catch (MessagingException | IOException | RuntimeException | Error failure) {
            for (File file : staging.files) {
                try {
                    java.nio.file.Files.deleteIfExists(file.toPath());
                } catch (IOException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }
}
