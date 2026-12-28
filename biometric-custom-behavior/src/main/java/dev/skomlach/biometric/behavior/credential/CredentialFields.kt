package dev.skomlach.biometric.behavior.credential

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import java.util.WeakHashMap

/** One subscription per logical form. Focus can move freely between cells. */
internal class CredentialFields(
    private val session: CredentialTypingSession,
    private val fields: List<EditText>
) : AutoCloseable, View.OnAttachStateChangeListener {
    private companion object {
        val subscribed = WeakHashMap<EditText, Unit>()
    }

    private var closed = false
    private val listeners = fields.indices.map { position ->
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (closed) return
                val editor = session.channel == CredentialChannel.EDITOR
                session.append(if (editor) start else position, (editor || start == 0) && before == 0 && count == 1)
            }
        }
    }

    init {
        val expected = if (session.channel == CredentialChannel.EDITOR) 1 else session.channel.digits
        require(expected > 0 && fields.size == expected && fields.distinct().size == expected)
        check(fields.none { it in subscribed })
        fields.forEach { subscribed[it] = Unit }
        try {
            if (fields.any { it.length() != 0 }) session.invalidate()
            fields.forEachIndexed { index, field ->
                field.addOnAttachStateChangeListener(this)
                field.addTextChangedListener(listeners[index])
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = session.close()

    override fun close() {
        if (closed) return
        closed = true
        fields.forEachIndexed { index, field ->
            field.removeTextChangedListener(listeners[index])
            field.removeOnAttachStateChangeListener(this)
            subscribed.remove(field)
        }
    }
}
