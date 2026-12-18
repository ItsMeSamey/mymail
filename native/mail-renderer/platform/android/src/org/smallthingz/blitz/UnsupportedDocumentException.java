package org.smallthingz.blitz;

/** The compact Android layout cannot represent this document within its supported bounds. */
public final class UnsupportedDocumentException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public static UnsupportedDocumentException tableRowSpan() {
        return new UnsupportedDocumentException("Table cell spans multiple rows");
    }

    private final boolean interactiveTableBudget;

    UnsupportedDocumentException(String message) { this(message, false); }

    private UnsupportedDocumentException(String message, boolean interactiveTableBudget) {
        super(message);
        this.interactiveTableBudget = interactiveTableBudget;
    }

    static UnsupportedDocumentException tableBudgetExceeded() {
        return new UnsupportedDocumentException("Table exceeds the interactive Android widget budget", true);
    }

    public boolean isInteractiveTableBudget() { return interactiveTableBudget; }
}
