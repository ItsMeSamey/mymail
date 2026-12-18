package app.smallthings.email.legacy.mailstore;


import java.util.IdentityHashMap;
import java.util.Map;

import app.smallthings.email.legacy.mail.Part;


public class MessageCryptoAnnotations {
    // A repaired LocalMessage may have equal mailbox coordinates but a
    // different MIME tree. Only the exact node can own a replacement.
    private final Map<Part, CryptoResultAnnotation> annotations = new IdentityHashMap<>(2);

    public void put(Part part, CryptoResultAnnotation annotation) {
        annotations.put(part, annotation);
    }

    public CryptoResultAnnotation get(Part part) {
        return annotations.get(part);
    }

    public boolean has(Part part) {
        return annotations.containsKey(part);
    }

    public boolean isEmpty() {
        return annotations.isEmpty();
    }

    public Part findKeyForAnnotationWithReplacementPart(Part part) {
        for (Map.Entry<Part, CryptoResultAnnotation> entry : annotations.entrySet()) {
            if (part == entry.getValue().getReplacementData()) {
                return entry.getKey();
            }
        }
        return null;
    }
}
