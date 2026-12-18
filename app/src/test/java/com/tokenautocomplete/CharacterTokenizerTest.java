package com.tokenautocomplete;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;

public class CharacterTokenizerTest {
    @Test
    public void configuredSingleCharacterTriggersAndSuffixRemainDistinct() {
        CharacterTokenizer tokenizer = new CharacterTokenizer(Arrays.asList(',', ';'), ",");
        assertTrue(tokenizer.containsTokenTerminator(","));
        assertTrue(tokenizer.containsTokenTerminator(";"));
        assertFalse(tokenizer.containsTokenTerminator(" "));
        assertEquals("name@example.invalid,", tokenizer.wrapTokenValue("name@example.invalid"));
    }

    @Test
    public void customDelimiterCanBeDetectedWithoutAppendingText() {
        CharacterTokenizer tokenizer = new CharacterTokenizer(Collections.singletonList(' '), "");
        assertTrue(tokenizer.containsTokenTerminator(" "));
        assertFalse(tokenizer.containsTokenTerminator(","));
        assertEquals("name", tokenizer.wrapTokenValue("name"));
    }
}
