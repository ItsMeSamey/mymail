package app.smallthings.email.legacy.helper;

import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider;
import app.smallthings.email.compat.html.cleaner.HtmlProcessor;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ReaderExternalImageConsentTest {
    private final HtmlProcessor processor = new HtmlProcessor(Collections.emptySet(), new HtmlHeadPrefixProvider() {
        @Override public String getHeadHtml() { return ""; }
        @Override public String getHeadPrefixHtml() { return "<!--generated-->"; }
    });

    private boolean detected(String authored) {
        return Utility.hasExternalImages(processor.processForDisplay(authored));
    }

    @Test public void detectsStandaloneCellBackground() {
        assertTrue(detected("<table background='https://example.test/table.png'><tr><td>Notice</td></tr></table>"));
        assertTrue(detected("<table><tr><td background='HTTP://example.test/cell.png'>Notice</td></tr></table>"));
    }

    @Test public void detectsBackgroundImageInSenderStylesheet() {
        assertTrue(detected("<style>.notice {background-image:URL('https://example.test/header.png')}</style><p class=notice>Notice</p>"));
    }

    @Test public void detectsInlineBackgroundWhenThereIsNoImgElement() {
        assertTrue(detected("<p style='color:#222; background: white url(https://example.test/paper.png) center'>Hello</p>"));
    }

    @Test public void leavesLinksLocalImagesAndCssTextAlone() {
        assertFalse(detected("<img src='cid:part'><a href='https://example.test/photo.png'>Photo</a>"));
        assertFalse(detected("<p style='background-image:url(cid:part)'>Photo</p>"));
        assertFalse(detected("<style>/* .note{background:url(https://example.test/photo.png)} */</style><p>Photo</p>"));
        assertFalse(detected("<style>p::before{content:'x; background:url(https://example.test/photo.png)'}</style><p>Photo</p>"));
        assertFalse(detected("<p>Example: background=url(https://example.test/photo.png)</p>"));
    }

    @Test public void handlesCaseVariedHttpsOnDirectImages() {
        String image = "<img src='HTTPS://example.test/photo.png'>";
        assertTrue(detected(image));
        assertTrue(Utility.hasExternalImages(image));
    }

    @Test public void handlesSplitStylesheetsAndCharacterReferencesWithoutLinkHints() {
        StringBuilder source = new StringBuilder("<style>/*");
        while (source.length() < 8180) source.append('x');
        source.append("*/ p{background-image:url(https://example.test/a)}</style>");
        assertTrue(Utility.hasExternalImages(source.toString()));
        assertTrue(Utility.hasExternalImages("<img src='&#104;ttps://example.test/a'>"));
        assertFalse(Utility.hasExternalImages("<!-- <img src='https://example.test/ignored'> -->"));
        assertFalse(Utility.hasExternalImages("<img data-src='https://example.test/ignored'>"));
    }
}
