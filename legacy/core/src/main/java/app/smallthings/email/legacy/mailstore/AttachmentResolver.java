package app.smallthings.email.legacy.mailstore;


import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Stack;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.logging.Log;

import app.smallthings.email.legacy.mail.Body;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.Multipart;
import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor;


/**
 * This class is used to encapsulate a message part, providing an interface to
 * get relevant info for a given Content-ID URI.
 *
 * The point of this class is to keep the Content-ID loading code agnostic of
 * the underlying part structure.
 */
public class AttachmentResolver {
    private static final String TAG = "AttachmentResolver";

    Map<String,Uri> contentIdToAttachmentUriMap;


    private AttachmentResolver(Map<String, Uri> contentIdToAttachmentUriMap) {
        this.contentIdToAttachmentUriMap = contentIdToAttachmentUriMap;
    }

    public boolean hasContentIds() {
        return !contentIdToAttachmentUriMap.isEmpty();
    }

    @Nullable
    public Uri getAttachmentUriForContentId(String cid) {
        return contentIdToAttachmentUriMap.get(cid);
    }

    @WorkerThread
    public static AttachmentResolver createFromPart(Part part) {
        AttachmentInfoExtractor attachmentInfoExtractor = DI.get(AttachmentInfoExtractor.class);
        Map<String, Uri> contentIdToAttachmentUriMap = buildCidToAttachmentUriMap(attachmentInfoExtractor, part);
        return new AttachmentResolver(contentIdToAttachmentUriMap);
    }

    @WorkerThread
    static AttachmentResolver createFromPart(AttachmentInfoExtractor attachmentInfoExtractor, Part part,
            List<AttachmentViewInfo> attachments) {
        Map<Part, AttachmentViewInfo> extractedAttachments = new IdentityHashMap<>();
        for (AttachmentViewInfo attachment : attachments) {
            if (attachment.part != null) {
                extractedAttachments.put(attachment.part, attachment);
            }
        }
        return new AttachmentResolver(buildCidToAttachmentUriMap(attachmentInfoExtractor, part, extractedAttachments));
    }

    @VisibleForTesting
    static Map<String,Uri> buildCidToAttachmentUriMap(AttachmentInfoExtractor attachmentInfoExtractor,
            Part rootPart) {
        return buildCidToAttachmentUriMap(attachmentInfoExtractor, rootPart, Collections.emptyMap());
    }

    private static Map<String, Uri> buildCidToAttachmentUriMap(AttachmentInfoExtractor attachmentInfoExtractor,
            Part rootPart, Map<Part, AttachmentViewInfo> extractedAttachments) {
        HashMap<String,Uri> result = new HashMap<>();

        Stack<Part> partsToCheck = new Stack<>();
        partsToCheck.push(rootPart);

        while (!partsToCheck.isEmpty()) {
            Part part = partsToCheck.pop();

            Body body = part.getBody();
            if (body instanceof Multipart) {
                Multipart multipart = (Multipart) body;
                for (Part bodyPart : multipart.getBodyParts()) {
                    partsToCheck.push(bodyPart);
                }
            } else {
                try {
                    String contentId = part.getContentId();
                    if (contentId != null) {
                        AttachmentViewInfo attachmentInfo = extractedAttachments.get(part);
                        if (attachmentInfo == null) {
                            attachmentInfo = attachmentInfoExtractor.extractAttachmentInfo(part);
                        }
                        if (!attachmentInfo.isUnavailable()) {
                            result.put(contentId, attachmentInfo.internalUri);
                        }
                    }
                } catch (MessagingException e) {
                    Log.e(TAG, e, "Error extracting attachment info");
                }
            }
        }

        return Collections.unmodifiableMap(result);
    }

}
