package com.example.oldai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Vector;

import org.spongycastle.crypto.tls.AlertDescription;
import org.spongycastle.crypto.tls.CertificateRequest;
import org.spongycastle.crypto.tls.CipherSuite;
import org.spongycastle.crypto.tls.DefaultTlsClient;
import org.spongycastle.crypto.tls.NameType;
import org.spongycastle.crypto.tls.ProtocolVersion;
import org.spongycastle.crypto.tls.ServerName;
import org.spongycastle.crypto.tls.ServerNameList;
import org.spongycastle.crypto.tls.TlsAuthentication;
import org.spongycastle.crypto.tls.TlsClientProtocol;
import org.spongycastle.crypto.tls.TlsCredentials;
import org.spongycastle.crypto.tls.TlsExtensionsUtils;
import org.spongycastle.crypto.tls.TlsFatalAlert;

/**
 * HTTPS-запрос поверх собственного TLS 1.2 (Spongy Castle).
 * Системный TLS Android 2.3 понимает только TLS 1.0, а современные серверы его не принимают.
 */
final class TlsHttp {

    private TlsHttp() {
    }

    /**
     * @param connectHost к какому узлу подключаться (имя или IP); host используется для SNI и проверки сертификата
     * @param tls        true — шифрованное соединение (HTTPS), false — обычный HTTP (для адресов-IP в своей сети)
     * @param hostHeader значение заголовка Host (имя или имя:порт)
     * @param headers    пары «имя, значение», например {"x-goog-api-key", key}
     * @param body       тело запроса или null
     */
    static HttpReader.Response request(String method, String connectHost, String host, int port, boolean tls,
                                       String hostHeader, String path, String[] headers, byte[] body,
                                       CertVerifier verifier, int readTimeoutMs) throws IOException {
        Socket socket = new Socket();
        TlsClientProtocol protocol = null;
        try {
            socket.connect(new InetSocketAddress(connectHost, port), 20000);
            socket.setSoTimeout(readTimeoutMs);

            InputStream in;
            OutputStream out;
            if (tls) {
                protocol = new TlsClientProtocol(socket.getInputStream(), socket.getOutputStream(),
                        new SecureRandom());
                VerifyingClient client = new VerifyingClient(host, verifier);
                try {
                    protocol.connect(client);
                } catch (IOException e) {
                    if (client.verifyError != null) {
                        throw new IOException(client.verifyError);
                    }
                    throw new IOException("Не удалось установить защищённое соединение: " + e);
                }
                in = protocol.getInputStream();
                out = protocol.getOutputStream();
            } else {
                in = socket.getInputStream();
                out = socket.getOutputStream();
            }

            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("User-Agent: OldAI/1.0\r\n");
            req.append("Accept: application/json\r\n");
            req.append("Accept-Encoding: identity\r\n");
            req.append("Connection: close\r\n");
            if (headers != null) {
                for (int i = 0; i + 1 < headers.length; i += 2) {
                    req.append(headers[i]).append(": ").append(headers[i + 1]).append("\r\n");
                }
            }
            if (body != null) {
                req.append("Content-Length: ").append(body.length).append("\r\n");
            }
            req.append("\r\n");

            ByteArrayOutputStream all = new ByteArrayOutputStream();
            all.write(req.toString().getBytes("ISO-8859-1"));
            if (body != null) {
                all.write(body);
            }
            out.write(all.toByteArray());
            out.flush();

            return HttpReader.read(in, 8 * 1024 * 1024);
        } finally {
            if (protocol != null) {
                try {
                    protocol.close();
                } catch (IOException ignore) {
                    // соединение уже закрыто
                }
            }
            try {
                socket.close();
            } catch (IOException ignore) {
                // ничего
            }
        }
    }

    private static final class VerifyingClient extends DefaultTlsClient {
        private final String host;
        private final CertVerifier verifier;
        volatile String verifyError;

        VerifyingClient(String host, CertVerifier verifier) {
            this.host = host;
            this.verifier = verifier;
        }

        @Override
        public ProtocolVersion getMinimumVersion() {
            return ProtocolVersion.TLSv12;
        }

        @Override
        public int[] getCipherSuites() {
            return new int[]{
                    CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
                    CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                    CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA,
                    CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
                    CipherSuite.TLS_RSA_WITH_AES_128_CBC_SHA
            };
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Hashtable getClientExtensions() throws IOException {
            Hashtable extensions = TlsExtensionsUtils.ensureExtensionsInitialised(super.getClientExtensions());
            Vector names = new Vector();
            names.addElement(new ServerName(NameType.host_name, host)); // SNI
            TlsExtensionsUtils.addServerNameExtension(extensions, new ServerNameList(names));
            return extensions;
        }

        @Override
        public TlsAuthentication getAuthentication() throws IOException {
            return new TlsAuthentication() {
                public void notifyServerCertificate(org.spongycastle.crypto.tls.Certificate serverCertificate)
                        throws IOException {
                    org.spongycastle.asn1.x509.Certificate[] list = serverCertificate.getCertificateList();
                    List<byte[]> ders = new ArrayList<byte[]>();
                    for (int i = 0; i < list.length; i++) {
                        ders.add(list[i].getEncoded());
                    }
                    try {
                        verifier.verify(ders, host, System.currentTimeMillis());
                    } catch (CertVerifier.VerifyException e) {
                        verifyError = e.getMessage();
                        throw new TlsFatalAlert(AlertDescription.bad_certificate);
                    }
                }

                public TlsCredentials getClientCredentials(CertificateRequest certificateRequest)
                        throws IOException {
                    return null; // клиентский сертификат не нужен
                }
            };
        }
    }
}
