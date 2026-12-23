package dev.skomlach.biometric.consumer;

import androidx.activity.ComponentActivity;
import androidx.biometric.AuthenticationRequest;
import androidx.biometric.AuthenticationResultCallback;
import androidx.biometric.AuthenticationResultLauncher;
import androidx.fragment.app.Fragment;

import dev.skomlach.biometric.compat.auth.AuthenticationUtils;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.Executor;

import static org.junit.Assert.assertNotNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE)
public class JavaRegistrationTest {
    @Test public void originalJavaTypesAndStaticOverloadsRemainUsable() {
        ComponentActivity host = Robolectric.buildActivity(ComponentActivity.class).get();
        Fragment fragment = new Fragment();
        AuthenticationResultCallback callback = result -> {
            throw new AssertionError("A pending request should not finish");
        };
        Executor executor = Runnable::run;
        AuthenticationResultLauncher launcher =
                AuthenticationUtils.registerForAuthenticationResult(host, callback);
        launcher.launch(new AuthenticationRequest.Biometric.Builder("Verify").build());
        launcher.cancel();
        assertNotNull(AuthenticationUtils.registerForAuthenticationResult(host, executor, callback));
        assertNotNull(AuthenticationUtils.registerForAuthenticationResult(fragment, callback));
        assertNotNull(AuthenticationUtils.registerForAuthenticationResult(fragment, executor, callback));
    }
}
