package com.dnd.security;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Locale;

/** Adds Windows root certificates to Java's normal TLS trust for outgoing connections. */
public final class WindowsCertificateTrust {
    private static boolean initialized;

    private WindowsCertificateTrust() {}

    public static synchronized void initialize() {
        if (initialized) return;
        initialized = true;
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) return;
        try {
            SSLContext context = createContext();
            SSLContext.setDefault(context);
            HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory());
        } catch (GeneralSecurityException | IOException | SecurityException e) {
            System.getLogger(WindowsCertificateTrust.class.getName()).log(System.Logger.Level.ERROR,
                "Could not fully enable Windows certificate trust; secure connections may fail.", e);
        }
    }

    static SSLContext createContext() throws GeneralSecurityException, IOException {
        X509ExtendedTrustManager javaTrust = trustManager(null);
        KeyStore windowsRoots = KeyStore.getInstance("Windows-ROOT");
        windowsRoots.load(null, null);
        X509ExtendedTrustManager windowsTrust = trustManager(windowsRoots);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new CombinedTrustManager(javaTrust, windowsTrust)}, null);
        return context;
    }

    private static X509ExtendedTrustManager trustManager(KeyStore roots) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(roots);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509ExtendedTrustManager extended) return extended;
        }
        throw new GeneralSecurityException("No extended X.509 trust manager is available");
    }

    static final class CombinedTrustManager extends X509ExtendedTrustManager {
        private final X509ExtendedTrustManager javaTrust;
        private final X509ExtendedTrustManager windowsTrust;

        CombinedTrustManager(X509ExtendedTrustManager javaTrust, X509ExtendedTrustManager windowsTrust) {
            this.javaTrust = javaTrust;
            this.windowsTrust = windowsTrust;
        }

        @FunctionalInterface
        private interface Check {
            void run(X509ExtendedTrustManager manager) throws CertificateException;
        }

        private void check(Check check) throws CertificateException {
            try {
                check.run(javaTrust);
            } catch (CertificateException javaFailure) {
                try {
                    check.run(windowsTrust);
                } catch (CertificateException windowsFailure) {
                    windowsFailure.addSuppressed(javaFailure);
                    throw windowsFailure;
                }
            }
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check(manager -> manager.checkClientTrusted(chain, authType));
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check(manager -> manager.checkServerTrusted(chain, authType));
        }
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            check(manager -> manager.checkClientTrusted(chain, authType, socket));
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            check(manager -> manager.checkServerTrusted(chain, authType, socket));
        }
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            check(manager -> manager.checkClientTrusted(chain, authType, engine));
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            check(manager -> manager.checkServerTrusted(chain, authType, engine));
        }
        @Override public X509Certificate[] getAcceptedIssuers() {
            X509Certificate[] javaIssuers = javaTrust.getAcceptedIssuers();
            X509Certificate[] windowsIssuers = windowsTrust.getAcceptedIssuers();
            X509Certificate[] combined = Arrays.copyOf(javaIssuers, javaIssuers.length + windowsIssuers.length);
            System.arraycopy(windowsIssuers, 0, combined, javaIssuers.length, windowsIssuers.length);
            return combined;
        }
    }
}
