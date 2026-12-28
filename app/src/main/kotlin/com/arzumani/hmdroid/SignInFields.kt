package com.arzumani.hmdroid

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*

/** One native autofill input; a hold changes only its mask, never its text or identity. */
@SuppressLint("ViewConstructor") // Compose creates this view with its mandatory submit callback; no XML inflation.
class SignInFields(context: Context, origin: String, private val submit: (String, String, String) -> Unit) : LinearLayout(context) {
    private val username = EditText(context)
    private val password = EditText(context)
    private val address = EditText(context)
    private val reveal = HoldRevealButton(context)
    private val signIn = Button(context)
    init {
        orientation = VERTICAL
        fun EditText.configure(label: Int, type: Int) {
            hint = context.getString(label); contentDescription = context.getString(label)
            inputType = type; setSingleLine(true); textSize = 16f
            minHeight = dp(48); setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        username.configure(R.string.username, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL)
        username.setAutofillHints(View.AUTOFILL_HINT_USERNAME)
        password.configure(R.string.passphrase, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        password.transformationMethod = PasswordTransformationMethod.getInstance()
        password.setOnFocusChangeListener { _, focused -> if (!focused) conceal() }
        password.imeOptions = EditorInfo.IME_ACTION_GO
        password.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_GO) { send(); true } else false }
        address.configure(R.string.server_address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(origin)
        reveal.isAllCaps = false; signIn.isAllCaps = false
        reveal.text = context.getString(R.string.show)
        reveal.contentDescription = context.getString(R.string.hold_to_show)
        reveal.minWidth = dp(48); reveal.minHeight = dp(48)
        reveal.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (view.isEnabled) mask(false)
                MotionEvent.ACTION_MOVE -> if (event.x !in 0f..view.width.toFloat() || event.y !in 0f..view.height.toFloat()) conceal()
                MotionEvent.ACTION_UP -> { conceal(); view.performClick() }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE -> conceal()
            }
            true
        }
        reveal.setOnClickListener { conceal() }
        addView(username, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        row.addView(password, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(reveal, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(row)
        addView(address, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        signIn.text = context.getString(R.string.sign_in); signIn.minHeight = dp(48)
        signIn.setOnClickListener { send() }
        addView(signIn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun send() {
        conceal()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        submit(address.text.toString(), username.text.toString(), password.text.toString())
    }
    fun enabled(value: Boolean, foreground: Int, muted: Int, accent: Int, raised: Int) {
        if (!value) conceal()
        for (field in listOf(username, password, address)) { field.isEnabled = value; field.setTextColor(foreground); field.setHintTextColor(muted); field.backgroundTintList = ColorStateList.valueOf(accent) }
        for (button in listOf(reveal, signIn)) { button.isEnabled = value; button.setTextColor(if (value) accent else muted); button.backgroundTintList = ColorStateList.valueOf(raised) }
    }
    private fun mask(hidden: Boolean) {
        val start = password.selectionStart.coerceAtLeast(0); val end = password.selectionEnd.coerceAtLeast(0)
        password.transformationMethod = if (hidden) PasswordTransformationMethod.getInstance() else null
        password.setSelection(start.coerceAtMost(password.length()), end.coerceAtMost(password.length()))
        reveal.contentDescription = context.getString(if (password.transformationMethod == null) R.string.release_to_hide else R.string.hold_to_show)
    }
    private fun conceal() = mask(true)
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); if (!hasWindowFocus) conceal() }
    override fun onDetachedFromWindow() { conceal(); super.onDetachedFromWindow() }
}

@SuppressLint("AppCompatCustomView") // Platform momentary reveal uses explicit colors and a ComponentActivity host.
private class HoldRevealButton(context: Context) : Button(context) {
    override fun performClick(): Boolean = super.performClick()
}
