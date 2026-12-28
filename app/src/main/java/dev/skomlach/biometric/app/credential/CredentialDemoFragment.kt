package dev.skomlach.biometric.app.credential

import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import dev.skomlach.biometric.app.MainActivity
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.app.databinding.FragmentCredentialDemoBinding
import dev.skomlach.biometric.behavior.credential.CredentialChannel
import dev.skomlach.biometric.behavior.credential.CredentialGuard
import dev.skomlach.biometric.behavior.credential.CredentialProfileState
import dev.skomlach.biometric.behavior.credential.CredentialStatus
import dev.skomlach.biometric.behavior.credential.CredentialTypingSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A simulated account with public examples. The profile is isolated from provider enrollment. */
class CredentialDemoFragment : Fragment(R.layout.fragment_credential_demo) {
    private enum class Mode(val example: String, val cells: Boolean = false) {
        FOUR("2471"), SIX("247193"), FOUR_FIELDS("2471", true), FIVE_FIELDS("24719", true),
        SIX_FIELDS("247193", true), PASSWORD("SampleWord");

        val channel get() = if (this == PASSWORD) CredentialChannel.EDITOR else CredentialChannel.pin(example.length)
    }

    private var binding: FragmentCredentialDemoBinding? = null
    private var secure: AutoCloseable? = null
    private var guard: CredentialGuard? = null
    private var session: CredentialTypingSession? = null
    private var operation: Job? = null
    private val pin = StringBuilder()
    private var fields = emptyList<EditText>()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ui = FragmentCredentialDemoBinding.bind(view)
        binding = ui
        secure = (requireActivity() as MainActivity).acquireSecureContent()
        ui.method.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, item: View?, position: Int, id: Long) {
                ui.example.text = getString(R.string.credential_example, Mode.entries[position].example)
                ui.status.text = null
            }
        }
        ui.start.setOnClickListener { start(ui) }
        ui.verify.setOnClickListener { submit(ui) }
        ui.cancel.setOnClickListener { cancel() }
        ui.profileStatus.setOnClickListener {
            val mode = Mode.entries[ui.method.selectedItemPosition]
            val current = guard(ui)
            profileControls(ui, false)
            operation = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val profile = if (mode.cells) current.getPinFieldsProfileStatus(mode.example.length)
                        else current.getProfileStatus(mode.channel)
                    if (binding !== ui || !isResumed) return@launch
                    ui.status.text = when (profile.state) {
                        CredentialProfileState.UNAVAILABLE -> getString(R.string.credential_missing)
                        CredentialProfileState.UNSTABLE -> getString(R.string.credential_unstable)
                        CredentialProfileState.EMPTY -> getString(R.string.credential_empty)
                        CredentialProfileState.READY -> getString(R.string.credential_ready)
                        CredentialProfileState.LEARNING -> getString(R.string.credential_visits,
                            profile.trustedVisits, CredentialGuard.REQUIRED_VISITS)
                    }
                } finally {
                    profileControls(ui, true)
                }
            }
        }
        ui.forget.setOnClickListener {
            val current = guard(ui)
            guard = null
            profileControls(ui, false)
            operation = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    current.forget()
                    ui.status.setText(R.string.credential_cleared)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ui.status.setText(R.string.credential_failure)
                } finally {
                    profileControls(ui, true)
                }
            }
        }
    }

    private fun guard(ui: FragmentCredentialDemoBinding) =
        guard ?: CredentialGuard("practice", "demo1") {
            isResumed && binding === ui
        }.also { guard = it }

    private fun start(ui: FragmentCredentialDemoBinding) {
        if (!isResumed || session != null || operation?.isActive == true) return
        val mode = Mode.entries[ui.method.selectedItemPosition]
        val password = mode == Mode.PASSWORD
        val current = guard(ui)
        ui.status.text = null
        controls(ui, true)
        if (!password && !mode.cells) {
            val active = current.begin(mode.channel)
            session = active
            keypad(ui, mode.example.length, active)
            return
        }
        val row = LinearLayout(requireContext()).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        ui.entry.addView(row)
        val size = if (password) 1 else mode.example.length
        fields = List(size) { index ->
            EditText(requireContext()).apply {
                isSaveEnabled = false
                isSingleLine = true
                minHeight = (48 * resources.displayMetrics.density).toInt()
                imeOptions = if (index == size - 1) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
                if (password) {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setHint(R.string.credential_password)
                } else {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    contentDescription = getString(R.string.credential_position, index + 1, size)
                    gravity = android.view.Gravity.CENTER
                    filters = arrayOf(InputFilter.LengthFilter(1))
                }
                row.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        val active = if (password) current.bindPassword(fields.single()) else current.bindPin(*fields.toTypedArray())
        session = active
        fields.dropLast(1).forEachIndexed { index, cell ->
            cell.doAfterTextChanged {
                if (session === active && cell.length() == 1) fields[index + 1].requestFocus()
            }
        }
        fields.last().setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) submit(ui) }
        }
        fields.first().requestFocus()
    }

    private fun keypad(ui: FragmentCredentialDemoBinding, size: Int, active: CredentialTypingSession) {
        val count = TextView(requireContext()).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.entry.addView(count)
        fun update() { count.text = getString(R.string.credential_entered, pin.length, size) }
        update()
        for (keys in listOf("123", "456", "789", " 0<")) {
            val row = LinearLayout(requireContext()).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
            ui.entry.addView(row)
            for (key in keys) {
                val button = Button(requireContext()).apply {
                    text = if (key == '<') "⌫" else key.toString()
                    if (key == '<') contentDescription = getString(R.string.credential_delete)
                    if (key == ' ') visibility = View.INVISIBLE
                    setOnClickListener {
                        if (session !== active || operation?.isActive == true) return@setOnClickListener
                        if (key == '<' && pin.isNotEmpty()) {
                            pin.deleteCharAt(pin.lastIndex)
                            if (pin.isEmpty()) active.reset() else active.acceptedDelete()
                        } else if (key.isDigit() && pin.length < size) {
                            pin.append(key)
                            active.acceptedPress()
                        }
                        update()
                    }
                }
                row.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
    }

    private fun submit(ui: FragmentCredentialDemoBinding) {
        val active = session ?: return
        if (operation?.isActive == true || !isResumed) return
        val mode = Mode.entries[ui.method.selectedItemPosition]
        // This demo owns the example check. The timing module only evaluates the rhythm.
        val matchesExample = when {
            fields.isEmpty() -> mode.example.contentEquals(pin)
            mode.cells -> fields.indices.all { fields[it].text.singleOrNull() == mode.example[it] }
            else -> mode.example.contentEquals(fields.single().text)
        }
        if (!matchesExample) {
            ui.status.setText(R.string.credential_wrong)
            clearEntry(ui)
            return
        }
        val learn = ui.train.isChecked
        ui.entry.isVisible = false
        ui.verify.isEnabled = false
        ui.status.setText(R.string.credential_progress)
        operation = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val assessment = active.finish()
                if (session !== active || binding !== ui || !isResumed) return@launch
                when {
                    assessment.isStale -> ui.status.setText(R.string.credential_expired)
                    learn && assessment.status == CredentialStatus.LEARNING -> {
                        ui.status.text = if (active.confirmTrusted()) getString(R.string.credential_saved,
                            assessment.trustedVisits + 1, CredentialGuard.REQUIRED_VISITS)
                        else getString(R.string.credential_error_save)
                    }
                    else -> ui.status.text = getString(R.string.credential_passed, getString(when (assessment.status) {
                        CredentialStatus.FAMILIAR -> R.string.credential_familiar
                        CredentialStatus.UNUSUAL -> R.string.credential_unusual
                        CredentialStatus.LEARNING -> R.string.credential_learning
                        CredentialStatus.INVALID_INPUT -> R.string.credential_invalid
                        CredentialStatus.UNSTABLE -> R.string.credential_unstable
                        CredentialStatus.UNAVAILABLE -> R.string.credential_missing
                    }))
                }
                releaseGuard()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ui.status.setText(R.string.credential_failure)
            } finally {
                if (session === active) clearEntry(ui)
            }
        }
    }

    private fun profileControls(ui: FragmentCredentialDemoBinding, enabled: Boolean) {
        ui.method.isEnabled = enabled
        ui.profileStatus.isEnabled = enabled
        ui.start.isEnabled = enabled
        ui.forget.isEnabled = enabled
    }

    private fun controls(ui: FragmentCredentialDemoBinding, entering: Boolean) {
        ui.method.isEnabled = !entering
        ui.train.isEnabled = !entering
        ui.start.isVisible = !entering
        ui.forget.isVisible = !entering
        ui.profileStatus.isVisible = !entering
        ui.verify.isVisible = entering
        ui.verify.isEnabled = entering
        ui.entry.isVisible = entering
        ui.cancel.isVisible = entering
    }

    private fun clearEntry(ui: FragmentCredentialDemoBinding) {
        session?.close()
        session = null
        fields.forEach { it.text.clear() }
        fields = emptyList()
        pin.clear()
        ui.entry.removeAllViews()
        controls(ui, false)
    }

    private fun cancel() {
        val ui = binding ?: return
        if (session == null) return
        operation?.cancel()
        ui.status.setText(R.string.credential_canceled)
        clearEntry(ui)
    }

    private fun releaseGuard() {
        guard?.close()
        guard = null
    }

    override fun onPause() {
        cancel()
        super.onPause()
    }

    override fun onDestroyView() {
        releaseGuard()
        operation?.cancel()
        operation = null
        binding = null
        secure?.close()
        secure = null
        super.onDestroyView()
    }
}
