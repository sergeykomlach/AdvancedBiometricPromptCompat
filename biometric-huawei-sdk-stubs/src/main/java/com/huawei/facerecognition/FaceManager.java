package com.huawei.facerecognition;

import android.os.CancellationSignal;
import android.os.Handler;
import java.security.Signature;
import javax.crypto.Cipher;
import javax.crypto.Mac;

/** Compile-time declarations for the public API shared by SDK versions 1.0.1 and 1.1.1. */
public abstract class FaceManager {
    public abstract boolean isHardwareDetected();
    public abstract boolean hasEnrolledTemplates();
    public abstract void authenticate(
            CryptoObject crypto, CancellationSignal cancel, int flags,
            AuthenticationCallback callback, Handler handler);

    public abstract static class AuthenticationCallback {
        public void onAuthenticationError(int code, CharSequence message) {}
        public void onAuthenticationHelp(int code, CharSequence message) {}
        public void onAuthenticationSucceeded(AuthenticationResult result) {}
        public void onAuthenticationFailed() {}
    }

    public abstract static class AuthenticationResult {
        public abstract CryptoObject getCryptoObject();
    }

    public static final class CryptoObject {
        public CryptoObject(Signature signature) { throw unavailable(); }
        public CryptoObject(Cipher cipher) { throw unavailable(); }
        public CryptoObject(Mac mac) { throw unavailable(); }
        public Signature getSignature() { throw unavailable(); }
        public Cipher getCipher() { throw unavailable(); }
        public Mac getMac() { throw unavailable(); }

        private static UnsupportedOperationException unavailable() {
            return new UnsupportedOperationException("Compile-time declaration");
        }
    }
}
