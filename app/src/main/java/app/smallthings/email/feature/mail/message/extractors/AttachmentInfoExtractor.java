package app.smallthings.email.legacy.message.extractors;


import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import app.smallthings.email.legacy.helper.MimeTypeUtil;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.legacy.logging.Log;
import androidx.annotation.WorkerThread;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
import app.smallthings.email.legacy.mail.internet.MimeParameterDecoder;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mail.internet.MimeValue;
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo;
import app.smallthings.email.legacy.mailstore.DeferredFileBody;
import app.smallthings.email.legacy.mailstore.LocalMessage;
import app.smallthings.email.legacy.mailstore.LocalPart;
import app.smallthings.email.legacy.provider.AttachmentProvider;
import app.smallthings.email.legacy.provider.DecryptedFileProvider;


public class AttachmentInfoExtractor {
    private static final String TAG = "AttachmentInfoExtractor";

    private final Context context;


    AttachmentInfoExtractor(Context context) {
        this.context = context;
    }

    @WorkerThread
    public List<AttachmentViewInfo> extractAttachmentInfoForView(List<Part> attachmentParts)
            throws MessagingException {

        List<AttachmentViewInfo> attachments = new ArrayList<>();
        for (Part part : attachmentParts) {
            AttachmentViewInfo attachmentViewInfo = extractAttachmentInfo(part);
            attachments.add(attachmentViewInfo);
        }

        return attachments;
    }

    @WorkerThread
    public AttachmentViewInfo extractAttachmentInfo(Part part) throws MessagingException {
        Uri uri;
        long size;
        boolean isContentAvailable;
        boolean isUnavailable = false;

        if (part instanceof LocalPart) {
            LocalPart localPart = (LocalPart) part;
            AccountId accountId = localPart.getAccountId();
            long messagePartId = localPart.getPartId();
            size = localPart.getSize();
            isContentAvailable = part.getBody() != null;
            uri = AttachmentProvider.getAttachmentUri(accountId, messagePartId);
        } else if (part instanceof LocalMessage) {
            LocalMessage localMessage = (LocalMessage) part;
            AccountId accountId = localMessage.getAccountId();
            long messagePartId = localMessage.getMessagePartId();
            size = localMessage.getSize();
            isContentAvailable = part.getBody() != null;
            uri = AttachmentProvider.getAttachmentUri(accountId, messagePartId);
        } else {
            Body body = part.getBody();
            if (body instanceof DeferredFileBody) {
                DeferredFileBody decryptedTempFileBody = (DeferredFileBody) body;
                size = decryptedTempFileBody.getSize();
                uri = getDecryptedFileProviderUri(decryptedTempFileBody, part.getMimeType());
                isContentAvailable = uri != null;
                if (!isContentAvailable) {
                    uri = Uri.EMPTY;
                    isUnavailable = true;
                }
            } else {
                throw new IllegalArgumentException("Unsupported part type provided");
            }
        }

        return extractAttachmentInfo(part, uri, size, isContentAvailable, isUnavailable);
    }

    @Nullable
    @VisibleForTesting
    protected Uri getDecryptedFileProviderUri(DeferredFileBody decryptedTempFileBody, String mimeType) {
        Uri uri;
        try {
            File file = decryptedTempFileBody.getFile();
            if (!file.isFile()) {
                return null;
            }
            uri = DecryptedFileProvider.getUriForProvidedFile(
                    context, file, decryptedTempFileBody.getEncoding(), mimeType);
        } catch (IOException e) {
            Log.e(TAG, "Decrypted attachment file is unavailable");
            uri = null;
        }
        return uri;
    }

    public AttachmentViewInfo extractAttachmentInfoForDatabase(Part part) throws MessagingException {
        boolean isContentAvailable = part.getBody() != null;
        return extractAttachmentInfo(part, Uri.EMPTY, AttachmentViewInfo.UNKNOWN_SIZE, isContentAvailable, false);
    }

    @WorkerThread
    private AttachmentViewInfo extractAttachmentInfo(Part part, Uri uri, long size, boolean isContentAvailable,
            boolean isUnavailable) {
        boolean inlineAttachment = false;

        String mimeType = part.getMimeType();
        String contentTypeHeader = part.getContentType();
        String contentDisposition = part.getDisposition();

        MimeValue disposition = contentDisposition == null ? null : MimeParameterDecoder.decode(contentDisposition);
        String name = disposition == null ? null : disposition.getParameters().get("filename");
        if (name == null) {
            name = MimeUtility.getHeaderParameter(contentTypeHeader, "name");
        }

        if (name == null) {
            String extension = null;
            if (mimeType != null) {
                extension = MimeTypeUtil.getExtensionByMimeType(mimeType);
            }
            name = "noname" + ((extension != null) ? "." + extension : "");
        }

        // Render unavailable inline images as attachment rows so the reader can show their status.
        if (!isUnavailable && disposition != null &&
                disposition.getValue().matches("^(?i:inline)") &&
                part.getHeader(MimeHeader.HEADER_CONTENT_ID).length > 0 &&
                mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            inlineAttachment = true;
        }

        long attachmentSize = extractAttachmentSize(disposition, size);

        return new AttachmentViewInfo(mimeType, name, attachmentSize, uri, inlineAttachment, part, isContentAvailable,
                isUnavailable);
    }

    @WorkerThread
    private long extractAttachmentSize(@Nullable MimeValue disposition, long size) {
        if (size != AttachmentViewInfo.UNKNOWN_SIZE || disposition == null) {
            return size;
        }

        long result = AttachmentViewInfo.UNKNOWN_SIZE;
        String sizeParam = disposition.getParameters().get("size");
        if (sizeParam != null) {
            try {
                result = Integer.parseInt(sizeParam);
            } catch (NumberFormatException e) { /* ignore */ }
        }

        return result;
    }
}
