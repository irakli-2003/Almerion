package com.dnd.security;

import org.junit.Test;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.Socket;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import static org.junit.Assert.*;

public class WindowsCertificateTrustTest {
    @Test
    public void acceptsEitherTrustStoreAndRejectsAnUntrustedChain() throws Exception {
        RecordingTrust javaTrust = new RecordingTrust(true);
        RecordingTrust windowsTrust = new RecordingTrust(false);
        var combined = new WindowsCertificateTrust.CombinedTrustManager(javaTrust, windowsTrust);
        X509Certificate[] chain = new X509Certificate[0];

        combined.checkServerTrusted(chain, "RSA");
        assertEquals(1, javaTrust.calls);
        assertEquals(0, windowsTrust.calls);

        javaTrust.accept = false;
        windowsTrust.accept = true;
        combined.checkServerTrusted(chain, "RSA");
        assertEquals(1, windowsTrust.calls);

        windowsTrust.accept = false;
        try {
            combined.checkServerTrusted(chain, "RSA");
            fail("A chain rejected by both stores must not be trusted");
        } catch (CertificateException expected) {
            assertEquals(1, expected.getSuppressed().length);
        }
    }

    @Test
    public void preservesSocketAndEngineValidationContext() throws Exception {
        RecordingTrust javaTrust = new RecordingTrust(false);
        RecordingTrust windowsTrust = new RecordingTrust(true);
        var combined = new WindowsCertificateTrust.CombinedTrustManager(javaTrust, windowsTrust);
        X509Certificate[] chain = new X509Certificate[0];
        Socket socket = new Socket();
        SSLEngine engine = javax.net.ssl.SSLContext.getDefault().createSSLEngine();

        combined.checkServerTrusted(chain, "RSA", socket);
        assertSame(socket, javaTrust.socket);
        assertSame(socket, windowsTrust.socket);
        combined.checkServerTrusted(chain, "RSA", engine);
        assertSame(engine, javaTrust.engine);
        assertSame(engine, windowsTrust.engine);
        combined.checkClientTrusted(chain, "RSA", socket);
        assertSame(socket, windowsTrust.socket);
        combined.checkClientTrusted(chain, "RSA", engine);
        assertSame(engine, windowsTrust.engine);
    }

    private static final class RecordingTrust extends X509ExtendedTrustManager {
        boolean accept;
        int calls;
        Socket socket;
        SSLEngine engine;

        RecordingTrust(boolean accept) { this.accept = accept; }
        private void check() throws CertificateException {
            calls++;
            if (!accept) throw new CertificateException("not trusted");
        }
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException { check(); }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException { check(); }
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            this.socket = socket; check();
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            this.socket = socket; check();
        }
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            this.engine = engine; check();
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            this.engine = engine; check();
        }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
