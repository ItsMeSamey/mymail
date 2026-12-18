package com.tokenautocomplete;

import android.os.Parcelable;
import androidx.annotation.NonNull;

public interface Tokenizer extends Parcelable {
    /**
     * Return a complete string representation of the token. Often used to add commas after email
     * addresses when creating tokens
     *
     * This value must NOT include any leading or trailing whitespace
     *
     * @param unwrappedTokenValue the value to wrap
     * @return the token value with any expected delimiter characters
     */
    @NonNull
    CharSequence wrapTokenValue(CharSequence unwrappedTokenValue);

    /**
     * Return true if there is a character in the charSequence that should trigger token detection
     * @param charSequence source text to look at
     * @return true if charSequence contains a value that should end a token
     */
    boolean containsTokenTerminator(CharSequence charSequence);
}
