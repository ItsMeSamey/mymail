package com.tokenautocomplete;

import android.os.Parcel;
import android.os.Parcelable;
import androidx.annotation.NonNull;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Tokenizer with configurable array of characters to tokenize on.
 *
 * Created on 2/3/15.
 * @author mgod
 */
public class CharacterTokenizer implements Tokenizer {
    private ArrayList<Character> splitChar;
    private String tokenTerminator;

    @SuppressWarnings("WeakerAccess")
    public CharacterTokenizer(List<Character> splitChar, String tokenTerminator){
        super();
        this.splitChar = new ArrayList<>(splitChar);
        this.tokenTerminator = tokenTerminator;
    }

    @Override
    public boolean containsTokenTerminator(CharSequence charSequence) {
        for (int i = 0; i < charSequence.length(); ++i) {
            if (splitChar.contains(charSequence.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    @Override
    @NonNull
    public CharSequence wrapTokenValue(CharSequence text) {
        CharSequence wrappedText = text + tokenTerminator;

        if (text instanceof Spanned) {
            SpannableString sp = new SpannableString(wrappedText);
            TextUtils.copySpansFrom((Spanned) text, 0, text.length(),
                    Object.class, sp, 0);
            return sp;
        } else {
            return wrappedText;
        }
    }

    public static final Parcelable.Creator<CharacterTokenizer> CREATOR = new Parcelable.Creator<CharacterTokenizer>() {
        @SuppressWarnings("unchecked")
        public CharacterTokenizer createFromParcel(Parcel in) {
            return new CharacterTokenizer(in);
        }

        public CharacterTokenizer[] newArray(int size) {
            return new CharacterTokenizer[size];
        }
    };

    @Override
    public int describeContents() {
        return 0;
    }

    @SuppressWarnings({"WeakerAccess", "unchecked", "deprecation"})
    CharacterTokenizer(Parcel in) {
        this(
            in.readArrayList(Character.class.getClassLoader()),
            in.readString()
        );
    }

    @Override
    public void writeToParcel(Parcel parcel, int i) {
        parcel.writeList(splitChar);
        parcel.writeString(tokenTerminator);
    }
}
