package dev.skomlach.biometric.app

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import dev.skomlach.biometric.app.utils.demoFactors
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import dev.skomlach.biometric.compat.compose.rememberAuthenticationLauncher

// The launcher Activity is a manifest entry point in the test application.
@Suppress("LibraryEntitiesShouldNotBePublic")
class ComposeDemoActivity : AppCompatActivity() {
    private val prompt by viewModels<DemoPromptState>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fitDemoToPane()
        var dashboard by mutableStateOf<DemoState?>(null)
        val demo = MobileDemo(this) { dashboard = it }
        demo.perform("state")
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(
                primary = colorResource(R.color.purple_200), onPrimary = colorResource(R.color.black)
            ) else lightColorScheme(
                primary = colorResource(R.color.purple_500), onPrimary = colorResource(R.color.white)
            )
            MaterialTheme(colorScheme = colors) {
                val launcher = rememberAuthenticationLauncher { result ->
                    prompt.running = false
                    prompt.status = result.demoStatus()
                }
                BackHandler(enabled = prompt.running) { launcher.cancel() }
                val state = dashboard ?: return@MaterialTheme
                fun perform(action: String, value: String) {
                    if (prompt.running) return
                    prompt.version = state.version
                    prompt.status = if (demo.perform(action, value)) ""
                    else getString(R.string.unexpected_error_happens)
                }
                Dashboard(state, prompt, ::perform, launcher::cancel) { key ->
                    if (prompt.running) return@Dashboard
                    prompt.version = state.version
                    prompt.status = ""
                    demo.prepare(key) { data ->
                        if (data == null) return@prepare
                        // A terminal callback can arrive synchronously inside launch().
                        prompt.running = true
                        val accepted = try {
                            launcher.launch(this@ComposeDemoActivity, data)
                        } catch (_: RuntimeException) {
                            false
                        }
                        if (!accepted) {
                            prompt.running = false
                            prompt.status = getString(R.string.unexpected_error_happens)
                        }
                    }
                }
            }
        }
    }
}

// The launcher survives configuration changes but cannot resume a prompt after process death.
internal class DemoPromptState : ViewModel() {
    var running by mutableStateOf(false)
    var status by mutableStateOf("")
    var version by mutableStateOf(0)
}

internal fun CompatAuthenticationResult.demoStatus(): String {
    fun describe(status: String, factors: Set<AuthenticationResult>): String {
        val detail = factors.demoFactors(success = status == "success")
        return if (detail.isEmpty()) status else "$status · $detail"
    }
    return when (this) {
        is CompatAuthenticationResult.Success -> describe("success", results)
        is CompatAuthenticationResult.Error -> describe("error", results)
        is CompatAuthenticationResult.Canceled -> describe("canceled", results)
        is CompatAuthenticationResult.CustomFallbackSelected -> "fallback"
    }
}

@Composable
@Suppress("FunctionNaming") // Compose UI functions use PascalCase.
private fun Dashboard(
    state: DemoState,
    prompt: DemoPromptState,
    perform: (String, String) -> Unit,
    cancel: () -> Unit,
    authenticate: (String) -> Unit
) {
    val busy = state.pending || prompt.running
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(stringResource(R.string.compose_app_name), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                Text(state.device, style = MaterialTheme.typography.bodyMedium)
                state.settings.forEach { setting ->
                    Row(
                        button.toggleable(setting.checked, enabled = !busy, role = Role.Checkbox) {
                            perform("toggle", setting.key)
                        },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(setting.checked, onCheckedChange = null, enabled = !busy)
                        Text(setting.label, Modifier.padding(start = 12.dp))
                    }
                }
                val status = if (busy) state.actions.getValue("pending")
                    else state.message.ifEmpty { prompt.status.takeIf { prompt.version == state.version }.orEmpty() }
                        .ifEmpty { state.result }
                Text(status, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                if (prompt.running) {
                    FilledTonalButton(cancel, button) { Text(state.actions.getValue("cancel")) }
                }
                @Composable fun action(name: String) {
                    FilledTonalButton({ perform(name, "") }, button, enabled = !busy) {
                        Text(state.actions.getValue(name), textAlign = TextAlign.Center)
                    }
                }
                action("signature")
                action("setup")
                state.requests.forEach { route ->
                    key(route.key) {
                        Button({ authenticate(route.key) }, button, enabled = !busy) {
                            Text("${route.api}/${route.type}", textAlign = TextAlign.Center)
                        }
                    }
                }
                action("refresh")
                action("logs")
                action("scan")
            }
        }
    }
}
