package app.smallthings.email.legacy.mailstore;


import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.spi.FileSystemProvider;

import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.legacy.mailstore.util.FileFactory;
import net.thunderbird.components.core.logging.testing.TestLogger;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.output.ByteArrayOutputStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


public class DeferredFileBodyTest {
    public static final String TEST_ENCODING = "test-encoding";
    public static final byte[] TEST_DATA_SHORT = "test data".getBytes();
    public static final byte[] TEST_DATA_LONG = "test data long enough to be file backed".getBytes();
    public static final int TEST_THRESHOLD = 15;


    private File createdFile;
    private DeferredFileBody deferredFileBody;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();


    @Before
    public void setUp() throws Exception {
        Log.logger = new TestLogger();
        FileFactory fileFactory = new FileFactory() {
            @Override
            public File createFile() throws IOException {
                assertNull("only a single file should be created", createdFile);
                createdFile = File.createTempFile("test", "tmp");
                createdFile.deleteOnExit();
                return createdFile;
            }
        };

        deferredFileBody = new DeferredFileBody(TEST_THRESHOLD, fileFactory, TEST_ENCODING);
    }

    @Test
    public void withShortData__getLength__shouldReturnWrittenLength() throws Exception {
        writeShortTestData();

        assertNull(createdFile);
        assertEquals(TEST_DATA_SHORT.length, deferredFileBody.getSize());
    }

    @Test
    public void withLongData__getLength__shouldReturnWrittenLength() throws Exception {
        writeLongTestData();

        assertNotNull(createdFile);
        assertEquals(TEST_DATA_LONG.length, deferredFileBody.getSize());
    }

    @Test
    public void withShortData__shouldReturnData() throws Exception {
        writeShortTestData();

        InputStream inputStream = deferredFileBody.getInputStream();
        byte[] data = IOUtils.toByteArray(inputStream);

        assertNull(createdFile);
        assertArrayEquals(TEST_DATA_SHORT, data);
    }

    @Test
    public void withLongData__shouldReturnData() throws Exception {
        writeLongTestData();

        InputStream inputStream = deferredFileBody.getInputStream();
        byte[] data = IOUtils.toByteArray(inputStream);
        InputStream fileInputStream = new FileInputStream(createdFile);
        byte[] dataFromFile = IOUtils.toByteArray(fileInputStream);

        assertArrayEquals(TEST_DATA_LONG, data);
        assertArrayEquals(TEST_DATA_LONG, dataFromFile);
    }

    @Test
    public void withShortData__getFile__shouldWriteDataToFile() throws Exception {
        writeShortTestData();

        File returnedFile = deferredFileBody.getFile();
        InputStream fileInputStream = new FileInputStream(returnedFile);
        byte[] dataFromFile = IOUtils.toByteArray(fileInputStream);

        assertSame(createdFile, returnedFile);
        assertSame(returnedFile, deferredFileBody.getFile());
        assertArrayEquals(TEST_DATA_SHORT, dataFromFile);
    }

    @Test
    public void getFileRetriesFromOriginalBytesAfterAnUnwritablePath() throws Exception {
        File badFile = new File(temporaryFolder.getRoot(), "missing-parent/body");
        File writableFile = temporaryFolder.newFile();
        FileFactory fileFactory = mock(FileFactory.class);
        when(fileFactory.createFile()).thenReturn(badFile, writableFile);
        deferredFileBody = new DeferredFileBody(TEST_THRESHOLD, fileFactory, TEST_ENCODING);
        writeShortTestData();

        assertThrows(IOException.class, deferredFileBody::getFile);
        assertFalse(badFile.exists());
        assertEquals(TEST_DATA_SHORT.length, deferredFileBody.getSize());
        try (InputStream input = deferredFileBody.getInputStream()) {
            assertArrayEquals(TEST_DATA_SHORT, IOUtils.toByteArray(input));
        }

        assertSame(writableFile, deferredFileBody.getFile());
        assertSame(writableFile, deferredFileBody.getFile());
        assertArrayEquals(TEST_DATA_SHORT, Files.readAllBytes(writableFile.toPath()));
        verify(fileFactory, times(2)).createFile();
    }

    @Test
    public void getFilePreservesExistingDataAndRetriesAfterFactoryFailure() throws Exception {
        File existingFile = temporaryFolder.newFile();
        Files.write(existingFile.toPath(), TEST_DATA_LONG);
        File newFile = new File(temporaryFolder.getRoot(), "new-body");
        FileFactory fileFactory = mock(FileFactory.class);
        IOException factoryFailure = new IOException("No temporary file available");
        when(fileFactory.createFile()).thenThrow(factoryFailure).thenReturn(existingFile, newFile);
        deferredFileBody = new DeferredFileBody(TEST_THRESHOLD, fileFactory, TEST_ENCODING);
        writeShortTestData();

        assertSame(factoryFailure, assertThrows(IOException.class, deferredFileBody::getFile));
        assertThrows(IOException.class, deferredFileBody::getFile);
        assertArrayEquals(TEST_DATA_LONG, Files.readAllBytes(existingFile.toPath()));
        assertEquals(TEST_DATA_SHORT.length, deferredFileBody.getSize());
        assertSame(newFile, deferredFileBody.getFile());
        assertArrayEquals(TEST_DATA_SHORT, Files.readAllBytes(newFile.toPath()));
    }

    @Test
    public void newWriteReplacesTheBodyWithoutChangingPreviouslyExportedBytes() throws Exception {
        writeShortTestData();
        File previousFile = deferredFileBody.getFile();
        byte[] replacement = { 1, 2, 3 };

        try (OutputStream output = deferredFileBody.getOutputStream()) {
            output.write(replacement);
        }

        assertEquals(replacement.length, deferredFileBody.getSize());
        try (InputStream input = deferredFileBody.getInputStream()) {
            assertArrayEquals(replacement, IOUtils.toByteArray(input));
        }
        assertArrayEquals(TEST_DATA_SHORT, Files.readAllBytes(previousFile.toPath()));
    }

    @Test
    public void getFileDropsPartialCandidateAndRetriesAfterWriteFailure() throws Exception {
        assertMaterializationRetriesAfterOutputFailure(false);
    }

    @Test
    public void getFileDropsUnclosedCandidateAndRetriesAfterCloseFailure() throws Exception {
        assertMaterializationRetriesAfterOutputFailure(true);
    }

    @Test
    public void withLongData__getFile__shouldReturnCreatedFile() throws Exception {
        writeLongTestData();

        File returnedFile = deferredFileBody.getFile();

        assertSame(createdFile, returnedFile);
    }

    @Test
    public void withShortData__writeTo__shouldWriteData() throws Exception {
        writeShortTestData();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        deferredFileBody.writeTo(baos);

        assertArrayEquals(TEST_DATA_SHORT, baos.toByteArray());
    }

    @Test
    public void writeToClosesItsInputAndLeavesTheOutputOpen() throws Exception {
        DeferredFileBody body = spy(deferredFileBody);
        InputStream input = spy(new ByteArrayInputStream(TEST_DATA_SHORT));
        ByteArrayOutputStream output = spy(new ByteArrayOutputStream());
        doReturn(input).when(body).getInputStream();

        body.writeTo(output);

        assertArrayEquals(TEST_DATA_SHORT, output.toByteArray());
        verify(input).close();
        verify(output, never()).close();
    }

    @Test
    public void writeToClosesItsInputWhenCopyFailsAndLeavesTheOutputOpen() throws Exception {
        DeferredFileBody body = spy(deferredFileBody);
        InputStream input = spy(new ByteArrayInputStream(TEST_DATA_SHORT));
        OutputStream output = mock(OutputStream.class);
        IOException writeFailure = new IOException("Output unavailable");
        doReturn(input).when(body).getInputStream();
        doThrow(writeFailure).when(output).write(any(byte[].class), anyInt(), anyInt());

        assertSame(writeFailure, assertThrows(IOException.class, () -> body.writeTo(output)));

        verify(input).close();
        verify(output, never()).close();
    }

    @Test(expected = UnsupportedOperationException.class)
    public void setEncoding__shouldThrow() throws Exception {
        deferredFileBody.setEncoding("anything");
    }

    @Test
    public void getEncoding__shouldReturnEncoding() throws Exception {
        assertEquals(TEST_ENCODING, deferredFileBody.getEncoding());
    }

    private void assertMaterializationRetriesAfterOutputFailure(boolean failOnClose) throws Exception {
        Path temporaryPath = temporaryFolder.newFile().toPath();
        Path candidatePath = mock(Path.class);
        FileSystem fileSystem = mock(FileSystem.class);
        FileSystemProvider provider = mock(FileSystemProvider.class);
        when(candidatePath.getFileSystem()).thenReturn(fileSystem);
        when(fileSystem.provider()).thenReturn(provider);
        when(provider.readAttributes(candidatePath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(Files.readAttributes(temporaryPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        when(provider.deleteIfExists(candidatePath)).thenAnswer(invocation -> Files.deleteIfExists(temporaryPath));

        // Use a real candidate file with a fault only on the path's output stream.
        File failedCandidate = new File(temporaryPath.toString()) {
            @Override
            public Path toPath() {
                return candidatePath;
            }
        };
        File retryFile = temporaryFolder.newFile();
        FileFactory fileFactory = mock(FileFactory.class);
        when(fileFactory.createFile()).thenReturn(failedCandidate, retryFile);
        deferredFileBody = new DeferredFileBody(TEST_THRESHOLD, fileFactory, TEST_ENCODING);
        writeShortTestData();

        IOException fault = new IOException(failOnClose ? "Could not close candidate" : "Could not write candidate");
        try (OutputStream actualFile = Files.newOutputStream(temporaryPath)) {
            OutputStream failingOutput = new OutputStream() {
                @Override
                public void write(int value) throws IOException {
                    actualFile.write(value);
                    if (!failOnClose) {
                        throw fault;
                    }
                }

                @Override
                public void close() throws IOException {
                    actualFile.close();
                    if (failOnClose) {
                        throw fault;
                    }
                }
            };
            when(provider.newOutputStream(candidatePath, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))
                    .thenReturn(failingOutput);

            assertSame(fault, assertThrows(IOException.class, deferredFileBody::getFile));
        }

        assertFalse(Files.exists(temporaryPath));
        assertEquals(TEST_DATA_SHORT.length, deferredFileBody.getSize());
        try (InputStream input = deferredFileBody.getInputStream()) {
            assertArrayEquals(TEST_DATA_SHORT, IOUtils.toByteArray(input));
        }
        assertSame(retryFile, deferredFileBody.getFile());
        assertArrayEquals(TEST_DATA_SHORT, Files.readAllBytes(retryFile.toPath()));
        verify(fileFactory, times(2)).createFile();
    }

    private void writeShortTestData() throws IOException {
        OutputStream outputStream = deferredFileBody.getOutputStream();
        outputStream.write(TEST_DATA_SHORT);
        outputStream.close();
    }

    private void writeLongTestData() throws IOException {
        OutputStream outputStream = deferredFileBody.getOutputStream();
        outputStream.write(TEST_DATA_LONG);
        outputStream.close();
    }
}
