import java.io.*;
import java.net.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import static java.nio.file.StandardOpenOption.*;

/** Cache the official Gradle Wrapper JAR; the wrapper owns distribution installation and Gradle invocation. */
class BootstrapWrapper {
    private static final int MAX_WRAPPER_BYTES = 1024 * 1024;

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    public static void main(String[] args) throws Exception {
        byte[] settings = Files.readAllBytes(Path.of(args[0]));
        var props = new Properties();
        props.load(new ByteArrayInputStream(settings));
        var release = Pattern.compile("https://services\\.gradle\\.org/distributions/(gradle-([0-9][0-9.a-zA-Z-]*)-(?:bin|all))\\.zip")
                .matcher(props.getProperty("distributionUrl", ""));
        String expected = props.getProperty("wrapperSha256Sum", "");
        if (!release.matches() || !expected.matches("[a-f0-9]{64}") || !props.getProperty("distributionSha256Sum", "").matches("[a-f0-9]{64}"))
            throw new IOException("Expected an official Gradle distribution with pinned wrapper and distribution SHA-256 values");
        String configured = System.getenv("GRADLE_USER_HOME");
        Path home = configured == null || configured.isBlank() ? Path.of(System.getProperty("user.home"), ".gradle") : Path.of(configured);
        Path cache = home.resolve("wrapper/bootstrap").resolve(sha(settings));
        Files.createDirectories(cache);
        Path jar = cache.resolve("gradle-wrapper.jar");
        try (var channel = FileChannel.open(cache.resolve("install.lock"), CREATE, WRITE); var lock = channel.lock()) {
            if (!Files.isRegularFile(jar) || Files.size(jar) > MAX_WRAPPER_BYTES || !expected.equals(sha(Files.readAllBytes(jar)))) {
                String version = release.group(2);
                byte[] bytes = fromDistribution(home.resolve("wrapper/dists").resolve(release.group(1)), version, expected);
                if (bytes == null) {
                    var url = URI.create("https://raw.githubusercontent.com/gradle/gradle/v" + version + "/gradle/wrapper/gradle-wrapper.jar").toURL();
                    System.err.println("Downloading Gradle Wrapper " + version);
                    var connection = open(url);
                    int timeout = Integer.parseInt(props.getProperty("networkTimeout", "10000"));
                    connection.setConnectTimeout(timeout);
                    connection.setReadTimeout(timeout);
                    try (var in = connection.getInputStream()) { bytes = in.readNBytes(MAX_WRAPPER_BYTES); }
                    if (!expected.equals(sha(bytes))) throw new IOException("Gradle Wrapper SHA-256 mismatch");
                }
                write(cache, jar, bytes);
            }
            // GradleWrapperMain reads its properties beside the JAR. Keep each project's exact pin isolated.
            Path properties = cache.resolve("gradle-wrapper.properties");
            if (!Files.isRegularFile(properties) || !Arrays.equals(settings, Files.readAllBytes(properties)))
                write(cache, properties, settings);
        }
        System.out.println(jar.toAbsolutePath());
    }

    private static byte[] fromDistribution(Path cache, String version, String expected) throws Exception {
        if (!Files.isDirectory(cache)) return null;
        try (var dirs = Files.list(cache)) {
            for (var dir : dirs.toList()) {
                Path plugin = dir.resolve("gradle-" + version + "/lib/plugins/gradle-wrapper-main-" + version + ".jar");
                if (!Files.isRegularFile(plugin)) continue;
                try (var zip = new ZipFile(plugin.toFile())) {
                    var entry = zip.getEntry("gradle-wrapper.jar");
                    if (entry == null) continue;
                    try (var in = zip.getInputStream(entry)) {
                        byte[] bytes = in.readNBytes(MAX_WRAPPER_BYTES);
                        if (expected.equals(sha(bytes))) return bytes;
                    }
                } catch (java.util.zip.ZipException ignored) { /* An incomplete distribution cannot provide the wrapper. */ }
            }
        }
        return null;
    }

    private static URLConnection open(URL url) throws IOException {
        String proxy = System.getenv("https_proxy");
        if (proxy == null || proxy.isBlank()) proxy = System.getenv("HTTPS_PROXY");
        if (System.getProperty("https.proxyHost") != null || proxy == null || proxy.isBlank()) return url.openConnection();
        URI address = URI.create(proxy);
        if (!"http".equalsIgnoreCase(address.getScheme()) || address.getHost() == null)
            throw new IOException("Configure https.proxyHost or an HTTP proxy for HTTPS tunnelling");
        return url.openConnection(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(address.getHost(), address.getPort() < 0 ? 80 : address.getPort())));
    }

    private static void write(Path directory, Path destination, byte[] data) throws IOException {
        Path temp = Files.createTempFile(directory, ".wrapper-", ".tmp");
        try {
            Files.write(temp, data);
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
