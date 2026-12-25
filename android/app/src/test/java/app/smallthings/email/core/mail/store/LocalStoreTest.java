package app.smallthings.email.legacy.mailstore;


import app.smallthings.email.legacy.mail.Part;
import app.smallthings.email.legacy.mail.internet.MimeBodyPart;
import app.smallthings.email.legacy.mail.internet.MessageExtractor;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.legacy.mail.internet.MimeMultipart;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.account.AccountIdFactory;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;


public class LocalStoreTest {
    private static final AccountId ACCOUNT_ID = AccountIdFactory.INSTANCE.create();

    @Test
    public void storedLookupIsLastChildFirstWhileMimeLookupPreservesWireOrder() throws Exception {
        LocalBodyPart first = new LocalBodyPart(ACCOUNT_ID, null, 123L, -1L);
        LocalBodyPart last = new LocalBodyPart(ACCOUNT_ID, null, 123L, -1L);
        first.setHeader("Content-Type", "text/plain");
        last.setHeader("Content-Type", "text/plain");
        MimeMultipart body = new MimeMultipart("boundary");
        body.addBodyPart(first);
        body.addBodyPart(last);
        MimeBodyPart root = new MimeBodyPart(body, "multipart/mixed");
        assertSame(last, LocalStore.findPartById(root, 123L));
        assertSame(first, MimeUtility.findFirstPartByMimeType(root, "tExT/pLaIn"));
        assertNull(MimeUtility.findFirstPartByMimeType(root, "multipart/mixed"));
        assertSame(first, MessageExtractor.preferredText(root, true));
    }

    @Test
    public void findPartById__withRootLocalBodyPart() throws Exception {
        LocalBodyPart searchRoot = new LocalBodyPart(ACCOUNT_ID, null, 123L, -1L);

        Part part = LocalStore.findPartById(searchRoot, 123L);

        assertSame(searchRoot, part);
    }

    @Test
    public void findPartById__withRootLocalMessage() throws Exception {
        LocalMessage searchRoot = new LocalMessage(null, "uid", null, mock(), mock());
        searchRoot.setMessagePartId(123L);

        Part part = LocalStore.findPartById(searchRoot, 123L);

        assertSame(searchRoot, part);
    }

    @Test
    public void findPartById__withNestedLocalBodyPart() throws Exception {
        LocalBodyPart searchRoot = new LocalBodyPart(ACCOUNT_ID, null, 1L, -1L);

        LocalBodyPart needlePart = new LocalBodyPart(ACCOUNT_ID, null, 123L, -1L);
        MimeMultipart mimeMultipart = new MimeMultipart("boundary");
        mimeMultipart.addBodyPart(needlePart);
        searchRoot.setBody(mimeMultipart);


        Part part = LocalStore.findPartById(searchRoot, 123L);


        assertSame(needlePart, part);
    }

    @Test
    public void findPartById__withNestedLocalMessagePart() throws Exception {
        LocalBodyPart searchRoot = new LocalBodyPart(ACCOUNT_ID, null, 1L, -1L);

        LocalMimeMessage needlePart = new LocalMimeMessage(ACCOUNT_ID, null, 123L);
        MimeMultipart mimeMultipart = new MimeMultipart("boundary");
        mimeMultipart.addBodyPart(new MimeBodyPart(needlePart));
        searchRoot.setBody(mimeMultipart);


        Part part = LocalStore.findPartById(searchRoot, 123L);


        assertSame(needlePart, part);
    }

    @Test
    public void findPartById__withTwoTimesNestedLocalMessagePart() throws Exception {
        LocalBodyPart searchRoot = new LocalBodyPart(ACCOUNT_ID, null, 1L, -1L);

        LocalMimeMessage needlePart = new LocalMimeMessage(ACCOUNT_ID, null, 123L);
        MimeMultipart mimeMultipartInner = new MimeMultipart("boundary");
        mimeMultipartInner.addBodyPart(new MimeBodyPart(needlePart));
        MimeMultipart mimeMultipart = new MimeMultipart("boundary");
        mimeMultipart.addBodyPart(new MimeBodyPart(mimeMultipartInner));
        searchRoot.setBody(mimeMultipart);


        Part part = LocalStore.findPartById(searchRoot, 123L);


        assertSame(needlePart, part);
    }
}
