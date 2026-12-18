package app.smallthings.email.legacy.mail.store.pop3;


import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.KeyManagementException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.util.List;

import app.smallthings.email.legacy.mail.AuthType;
import app.smallthings.email.legacy.mail.Authentication;
import app.smallthings.email.legacy.mail.AuthenticationFailedException;
import app.smallthings.email.legacy.mail.CertificateValidationException;
import app.smallthings.email.legacy.mail.ConnectionSecurity;
import app.smallthings.email.legacy.mail.LegacyMailLib;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.MissingCapabilityException;
import app.smallthings.email.legacy.mail.filter.Base64;
import app.smallthings.email.legacy.mail.filter.Hex;
import app.smallthings.email.legacy.mail.filter.PeekableInputStream;
import app.smallthings.email.legacy.mail.ssl.CertificateChainExtractor;
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory;
import javax.net.ssl.SSLException;
import app.smallthings.email.legacy.logging.Log;

import static app.smallthings.email.legacy.mail.LegacyMailLib.DEBUG_PROTOCOL_POP3;
import static app.smallthings.email.legacy.mail.NetworkTimeouts.SOCKET_CONNECT_TIMEOUT;
import static app.smallthings.email.legacy.mail.NetworkTimeouts.SOCKET_READ_TIMEOUT;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.AUTH_EXTERNAL_CAPABILITY;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.CAPA_COMMAND;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.PASS_COMMAND;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.SASL_CAPABILITY;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.STLS_CAPABILITY;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.STLS_COMMAND;
import static app.smallthings.email.legacy.mail.store.pop3.Pop3Commands.USER_COMMAND;


class Pop3Connection {
    private static final String TAG = "Pop3Connection";


    private final Pop3Settings settings;
    private final TrustedSocketFactory trustedSocketFactory;
    private Socket socket;
    private PeekableInputStream in;
    private BufferedOutputStream out;
    private Pop3Capabilities capabilities;

    /**
     * This value is {@code true} if the server supports the CAPA command but doesn't advertise
     * support for the TOP command OR if the server doesn't support the CAPA command and we
     * already unsuccessfully tried to use the TOP command.
     */
    private boolean topNotAdvertised;

    Pop3Connection(Pop3Settings settings,
            TrustedSocketFactory trustedSocketFactory) {
        this.settings = settings;
        this.trustedSocketFactory = trustedSocketFactory;
    }

    void open() throws MessagingException {
        try {
            socket = connect();
            in = new PeekableInputStream(socket.getInputStream(), Pop3Wire.BODY_WINDOW);
            out = new BufferedOutputStream(socket.getOutputStream(), 512);

            socket.setSoTimeout(SOCKET_READ_TIMEOUT);

            if (!isOpen()) {
                throw new MessagingException("Unable to connect socket");
            }

            String serverGreeting = executeSimpleCommand(null);

            capabilities = getCapabilities();

            if (settings.getConnectionSecurity() == ConnectionSecurity.STARTTLS_REQUIRED) {
                performStartTlsUpgrade(trustedSocketFactory, settings.getHost(), settings.getPort(), settings.getClientCertificateAlias());
            }

            performAuthentication(settings.getAuthType(), serverGreeting);
        } catch (SSLException e) {
            List<X509Certificate> certificateChain = CertificateChainExtractor.extract(e);
            if (certificateChain != null) {
                throw new CertificateValidationException(certificateChain, e);
            } else {
                throw new MessagingException("Unable to connect", e);
            }
        } catch (GeneralSecurityException gse) {
            throw new MessagingException(
                    "Unable to open connection to POP server due to security error.", gse);
        } catch (IOException ioe) {
            close();
            throw new MessagingException("Unable to open connection to POP server.", ioe);
        }
    }

    private Socket connect()
            throws IOException, MessagingException, NoSuchAlgorithmException, KeyManagementException {
        InetAddress[] inetAddresses = InetAddress.getAllByName(settings.getHost());

        IOException connectException = null;
        for (InetAddress address : inetAddresses) {
            try {
                return connectToAddress(address);
            } catch (IOException e) {
                Log.w(TAG, e, "Could not connect to %s", address);
                connectException = e;
            }
        }

        throw connectException != null ? connectException : new UnknownHostException();
    }

    private Socket connectToAddress(InetAddress address)
            throws IOException, MessagingException, NoSuchAlgorithmException, KeyManagementException {
        if (LegacyMailLib.isDebug() && LegacyMailLib.DEBUG_PROTOCOL_POP3) {
            Log.d(TAG, "Connecting to %s as %s", settings.getHost(), address);
        }

        InetSocketAddress socketAddress = new InetSocketAddress(address, settings.getPort());

        final Socket socket;
        if (settings.getConnectionSecurity() == ConnectionSecurity.SSL_TLS_REQUIRED) {
            socket = trustedSocketFactory.createSocket(null, settings.getHost(), settings.getPort(),
                    settings.getClientCertificateAlias());
        } else {
            socket = new Socket();
        }

        socket.connect(socketAddress, SOCKET_CONNECT_TIMEOUT);

        return socket;
    }

    /*
     * If STARTTLS is not available throws a CertificateValidationException which in Email
     * triggers a "Certificate error" notification that takes the user to the incoming
     * server settings for review. This might be needed if the account was configured with an obsolete
     * "STARTTLS (if available)" setting.
     */
    private void performStartTlsUpgrade(TrustedSocketFactory trustedSocketFactory,
            String host, int port, String clientCertificateAlias)
            throws MessagingException, NoSuchAlgorithmException, KeyManagementException, IOException {
        if (capabilities.stls) {
            executeSimpleCommand(STLS_COMMAND);

            socket = trustedSocketFactory.createSocket(
                    socket,
                    host,
                    port,
                    clientCertificateAlias);
            socket.setSoTimeout(SOCKET_READ_TIMEOUT);
            // STARTTLS gets a new source; the plain control window never
            // participates in reads from the upgraded socket.
            in = new PeekableInputStream(socket.getInputStream(), Pop3Wire.BODY_WINDOW);
            out = new BufferedOutputStream(socket.getOutputStream(), 512);
            if (!isOpen()) {
                throw new MessagingException("Unable to connect socket");
            }
            capabilities = getCapabilities();
        } else {
            throw new MissingCapabilityException(STLS_CAPABILITY);
        }

    }

    private void performAuthentication(AuthType authType, String serverGreeting)
            throws MessagingException, IOException {
        switch (authType) {
            case PLAIN:
                if (capabilities.authPlain) {
                    authPlain();
                } else {
                    login();
                }
                break;

            case CRAM_MD5:
                if (capabilities.cramMD5) {
                    authCramMD5();
                } else {
                    authAPOP(serverGreeting);
                }
                break;

            case EXTERNAL:
                if (capabilities.external) {
                    authExternal();
                } else {
                    throw new MissingCapabilityException(SASL_CAPABILITY + " " + AUTH_EXTERNAL_CAPABILITY);
                }
                break;

            default:
                throw new MessagingException(
                        "Unhandled authentication method: "+authType+" found in the server settings (bug).");
        }

    }

    boolean isOpen() {
        return (in != null && out != null && socket != null
                && socket.isConnected() && !socket.isClosed());
    }

    private Pop3Capabilities getCapabilities() throws IOException {
        try {
            executeSimpleCommand(CAPA_COMMAND);
        } catch (MessagingException unsupported) {
            // Unsupported CAPA leaves TOP available for probing.
            return new Pop3Capabilities();
        }
        int bits = 0;
        String response;
        while (!".".equals(response = readLine())) {
            if (response == null) throw new IOException("Incomplete POP3 capabilities");
            bits |= Pop3Capabilities.capaV1(response);
        }
        Pop3Capabilities advertised = new Pop3Capabilities(bits);
        if (!advertised.top) topNotAdvertised = true;
        return advertised;
    }

    private void login() throws MessagingException, IOException {
        executeSimpleCommand(USER_COMMAND + " " + settings.getUsername());
        try {
            executeSimpleCommand(PASS_COMMAND + " " + settings.getPassword(), true);
        } catch (Pop3ErrorResponse e) {
            throw new AuthenticationFailedException("USER/PASS failed", e, e.getResponseText());
        }
    }

    private void authPlain() throws MessagingException, IOException {
        executeSimpleCommand("AUTH PLAIN");
        try {
            byte[] encodedBytes = Base64.encodeBase64(("\000" + settings.getUsername()
                    + "\000" + settings.getPassword()).getBytes());
            executeSimpleCommand(new String(encodedBytes), true);
        } catch (Pop3ErrorResponse e) {
            throw new AuthenticationFailedException("AUTH PLAIN failed", e, e.getResponseText());
        }
    }

    private void authAPOP(String serverGreeting) throws MessagingException, IOException {
        // regex based on RFC 2449 (3.) "Greeting"
        String timestamp = serverGreeting.replaceFirst(
                "^\\+OK *(?:\\[[^\\]]+\\])?[^<]*(<[^>]*>)?[^<]*$", "$1");
        if ("".equals(timestamp)) {
            throw new MessagingException(
                    "APOP authentication is not supported");
        }
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new MessagingException(
                    "MD5 failure during POP3 auth APOP", e);
        }
        byte[] digest = md.digest((timestamp + settings.getPassword()).getBytes());
        String hexDigest = Hex.encodeHex(digest);
        try {
            executeSimpleCommand("APOP " + settings.getUsername() + " " + hexDigest, true);
        } catch (Pop3ErrorResponse e) {
            throw new AuthenticationFailedException("APOP failed", e, e.getResponseText());
        }
    }

    private void authCramMD5() throws MessagingException, IOException {
        String b64Nonce = executeSimpleCommand("AUTH CRAM-MD5").replace("+ ", "");

        String b64CRAM = Authentication.computeCramMd5(settings.getUsername(), settings.getPassword(), b64Nonce);
        try {
            executeSimpleCommand(b64CRAM, true);
        } catch (Pop3ErrorResponse e) {
            throw new AuthenticationFailedException("AUTH CRAM-MD5 failed", e, e.getResponseText());
        }
    }

    private void authExternal() throws MessagingException, IOException {
        try {
            executeSimpleCommand(
                    String.format("AUTH EXTERNAL %s",
                            Base64.encode(settings.getUsername())), false);
        } catch (Pop3ErrorResponse e) {
            throw new AuthenticationFailedException("AUTH EXTERNAL failed", e, e.getResponseText());
        }
    }

    private void writeLine(String s) throws IOException {
        out.write(s.getBytes());
        out.write('\r');
        out.write('\n');
        out.flush();
    }

    String executeSimpleCommand(String command) throws IOException, Pop3ErrorResponse {
        return executeSimpleCommand(command, false);
    }

    private String executeSimpleCommand(String command, boolean sensitive) throws IOException, Pop3ErrorResponse {
        if (command != null) {
            if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_POP3) {
                Log.d(TAG, ">>> %s", diagnosticCommand(command, sensitive));
            }

            writeLine(command);
        }

        String response = readLine();
        if (LegacyMailLib.isDebug() && DEBUG_PROTOCOL_POP3) {
            Log.d(TAG, "<<< %s", diagnosticResponse(response));
        }
        if (response.length() == 0 || response.charAt(0) != '+') {
            throw new Pop3ErrorResponse(response);
        }

        return response;
    }

    String readLine() throws IOException {
        return Pop3Wire.readLine(in);
    }

    static String diagnosticCommand(String command, boolean sensitive) {
        if (sensitive) return "[authentication]";
        int separator = command.indexOf(' ');
        String verb = separator < 0 ? command : command.substring(0, separator);
        return switch (verb) {
            case "CAPA", "STAT", "LIST", "UIDL", "RETR", "TOP", "DELE", "NOOP", "RSET", "QUIT", "STLS" -> verb;
            default -> "[command]";
        };
    }

    static String diagnosticResponse(String response) {
        if (response.equals("+OK") || response.startsWith("+OK ")) return "+OK";
        if (response.equals("-ERR") || response.startsWith("-ERR ")) return "-ERR";
        if (response.startsWith("+")) return "continuation";
        return "invalid response";
    }

    void close() {
        try {
            in.close();
        } catch (Exception e) {
            /*
             * May fail if the connection is already closed.
             */
        }
        try {
            out.close();
        } catch (Exception e) {
            /*
             * May fail if the connection is already closed.
             */
        }
        try {
            socket.close();
        } catch (Exception e) {
            /*
             * May fail if the connection is already closed.
             */
        }
        in = null;
        out = null;
        socket = null;
    }

    boolean supportsTop() {
        return capabilities.top;
    }

    boolean isTopNotAdvertised() {
        return topNotAdvertised;
    }

    void setSupportsTop(boolean supportsTop) {
        this.capabilities.top = supportsTop;
    }

    void setTopNotAdvertised(boolean topNotAdvertised) {
        this.topNotAdvertised = topNotAdvertised;
    }

    boolean supportsUidl() {
        return this.capabilities.uidl;
    }

    PeekableInputStream getInputStream() {
        return in;
    }
}
