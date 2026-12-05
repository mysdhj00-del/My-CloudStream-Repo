package com.ytube

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/** Holds the signed-in YouTube cookies (set from the plugin settings). */
object YtAuth {
    @Volatile
    var cookies: String = ""

    const val PREFS = "ytube_auth"
    const val KEY = "cookies"

    fun loadFrom(prefs: SharedPreferences) {
        cookies = prefs.getString(KEY, "") ?: ""
    }

    fun save(prefs: SharedPreferences, value: String) {
        cookies = value.trim()
        prefs.edit().putString(KEY, cookies).apply()
    }

    fun clear(prefs: SharedPreferences) {
        cookies = ""
        prefs.edit().remove(KEY).apply()
    }

    fun signedIn(): Boolean = cookies.contains("SAPISID")
}

/**
 * Sign-in UI (code-built, no resources): a WebView that opens the
 * real Google/YouTube sign-in page — the user signs in THEMSELVES,
 * the resulting youtube.com cookies are stored locally — or a
 * paste field for cookies copied from their own browser.
 * The password never touches this plugin.
 */
object YtAuthUi {
    fun show(ctx: Context, prefs: SharedPreferences) {
        runCatching {
            val layout = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 32, 48, 8)
            }
            val status = TextView(ctx).apply {
                text = if (YtAuth.signedIn()) {
                    "الحالة: مسجل الدخول ✓\nقسم «قوائمي» في الإضافة يعرض قوائم تشغيل حسابك."
                } else {
                    "الحالة: غير مسجل.\nسجّل دخولك بحساب يوتيوب الأصلي عشان قوائمك الشخصية تظهر في قسم «قوائمي»."
                }
            }
            layout.addView(status)
            val input = EditText(ctx).apply {
                hint = "أو الصق كوكيز يوتيوب هنا (من متصفحك)"
                setText(YtAuth.cookies)
                maxLines = 4
            }
            layout.addView(input)

            // Native credential bridge (his request): two NATIVE
            // fields that accept typing AND paste sit above the
            // WebView; a fill button writes the value into the
            // Google page itself via JS. The password is never
            // stored or sent anywhere — it only fills the official
            // page's field, exactly like typing it there.
            val emailField = EditText(ctx).apply {
                hint = "الإيميل (اكتب أو الصق هنا)"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                visibility = android.view.View.GONE
            }
            layout.addView(emailField)
            val passField = EditText(ctx).apply {
                hint = "كلمة السر (اكتب أو الصق هنا)"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                visibility = android.view.View.GONE
            }
            layout.addView(passField)
            val btnLogin = android.widget.Button(ctx).apply {
                text = "تسجيل الدخول"
                visibility = android.view.View.GONE
            }
            layout.addView(btnLogin)
            // v10 — manual confirm: the WebView auto-capture in
            // onPageFinished can miss the SAPISID cookie (race with
            // the redirect), leaving the user "signed in" in the
            // page but the addon still showing «سجّل دخولك».
            // This button reads the WebView's live youtube.com
            // cookie ON DEMAND and saves it when SAPISID is
            // present, so the user taps it after the YouTube page
            // loads instead of relying on the timing.
            val btnConfirm = android.widget.Button(ctx).apply {
                text = "تم تسجيل الدخول — احفظ الجلسة"
                visibility = android.view.View.GONE
            }
            layout.addView(btnConfirm)
            val hint = TextView(ctx).apply {
                text = "الصق الإيميل وكلمة السر في المربعات اللي فوق، ودوس «تسجيل الدخول» — الإضافة هتملّي صفحة جوجل وتدوس التالي بنفسها. الصفحة اللي تحت للعرض والتأكيد بس."
                visibility = android.view.View.GONE
            }
            layout.addView(hint)

            // The login WebView lives INSIDE this same dialog from
            // the start (hidden). Opening a SECOND dialog for it made
            // the soft keyboard never appear on the login page —
            // a fresh dialog window loses the IME binding, and
            // AlertDialog's FLAG_ALT_FOCUSABLE_IM blocks the rest.
            // One window throughout + clearing that flag fixes it.
            val wv = WebView(ctx)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true) }
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.setOnTouchListener { v, _ ->
                (v as WebView).requestFocusFromTouch()
                false
            }
            wv.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 850
            )
            wv.visibility = android.view.View.GONE
            layout.addView(wv)

            val dialog = AlertDialog.Builder(ctx)
                .setTitle("حساب يوتيوب")
                .setView(layout)
                .setPositiveButton("فتح تسجيل الدخول", null)
                .setNeutralButton("حفظ الكوكيز") { _, _ ->
                    YtAuth.save(prefs, input.text.toString())
                    Toast.makeText(ctx, "تم الحفظ", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("تسجيل الخروج") { _, _ ->
                    YtAuth.clear(prefs)
                    Toast.makeText(ctx, "تم تسجيل الخروج", Toast.LENGTH_SHORT).show()
                }
                .create()

            // ---- Auto-drive: the user NEVER types on the page. ----
            // He pastes email + password into the native fields and
            // taps ONE button; the plugin fills the official Google
            // page via JS and clicks its Next buttons itself. The
            // password is never stored or sent anywhere else.
            var autoSteps = 0
            fun fillInto(selector: String, value: String, then: () -> Unit) {
                val js = "(function(){var el=document.querySelector('" + selector + "');" +
                    "if(!el)return 'nf';" +
                    "var st=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;" +
                    "st.call(el," + org.json.JSONObject.quote(value) + ");" +
                    "el.dispatchEvent(new Event('input',{bubbles:true}));" +
                    "el.dispatchEvent(new Event('change',{bubbles:true}));" +
                    "el.focus();return 'ok';})()"
                wv.evaluateJavascript(js) { res ->
                    if (res != null && res.contains("ok")) then()
                }
            }
            fun clickNext(id: String) {
                val js = "(function(){var b=document.querySelector('#" + id + "');" +
                    "if(!b){var els=document.querySelectorAll('button,[role=button]');" +
                    "for(var i=0;i<els.length;i++){var t=els[i].textContent||'';" +
                    "if(t.indexOf('Next')>=0||t.indexOf('التالي')>=0){b=els[i];break;}}}" +
                    "if(b){b.click();return 'ok';}return 'nf';})()"
                wv.evaluateJavascript(js, null)
            }
            fun drive() {
                if (autoSteps >= 10) return
                val probe = "(function(){var p=document.querySelector('input[type=password]');" +
                    "if(p)return 'pass';var e=document.querySelector('input[type=email]');" +
                    "if(e)return 'email';return 'other';})()"
                wv.evaluateJavascript(probe) { res ->
                    when {
                        res != null && res.contains("pass") -> {
                            val v = passField.text.toString()
                            if (v.isEmpty()) {
                                hint.text = "الصق كلمة السر في المربع التاني وبعدين دوس «تسجيل الدخول»"
                            } else {
                                autoSteps++
                                hint.text = "بندخّل كلمة السر…"
                                fillInto("input[type=password]", v) {
                                    passField.setText("")
                                    clickNext("passwordNext")
                                }
                            }
                        }
                        res != null && res.contains("email") -> {
                            val v = emailField.text.toString().trim()
                            if (v.isEmpty()) {
                                hint.text = "الصق الإيميل في المربع الأول وبعدين دوس «تسجيل الدخول»"
                            } else {
                                autoSteps++
                                hint.text = "بندخّل الإيميل…"
                                fillInto("input[type=email]", v) {
                                    clickNext("identifierNext")
                                }
                            }
                        }
                        else -> {
                            hint.text = "لو جوجل طلب خطوة تأكيد (زي الموافقة من تليفونك)، كمّلها في الصفحة اللي تحت وبعدين دوس «تسجيل الدخول» تاني"
                        }
                    }
                }
            }

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null && url.startsWith("https://www.youtube.com")) {
                        val c = CookieManager.getInstance()
                            .getCookie("https://www.youtube.com") ?: ""
                        if (c.contains("SAPISID")) {
                            YtAuth.save(prefs, c)
                            Toast.makeText(
                                ctx, "تم تسجيل الدخول بنجاح ✓",
                                Toast.LENGTH_LONG
                            ).show()
                            runCatching { dialog.dismiss() }
                            return
                        }
                    }
                    if (wv.visibility == android.view.View.VISIBLE) drive()
                }
            }

            btnLogin.setOnClickListener {
                if (emailField.text.toString().isBlank() &&
                    passField.text.toString().isEmpty()
                ) {
                    Toast.makeText(
                        ctx, "الصق الإيميل وكلمة السر في المربعات الأول",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    drive()
                }
            }

            btnConfirm.setOnClickListener {
                val c = runCatching {
                    CookieManager.getInstance()
                        .getCookie("https://www.youtube.com") ?: ""
                }.getOrDefault("")
                if (c.contains("SAPISID")) {
                    YtAuth.save(prefs, c)
                    Toast.makeText(
                        ctx, "تم تسجيل الدخول بنجاح ✓",
                        Toast.LENGTH_LONG
                    ).show()
                    runCatching { dialog.dismiss() }
                } else {
                    Toast.makeText(
                        ctx,
                        "لم يتم الدخول بعد — أكمل تسجيل الدخول في الصفحة " +
                            "حتى تفتح يوتيوب بحسابك، ثم اضغط هذا الزر مجددًا",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            dialog.setOnShowListener {
                dialog.window?.clearFlags(
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                )
                dialog.window?.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                )
                dialog.window?.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT
                )
                // Override so the button swaps the view in-place
                // instead of dismissing the dialog.
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener {
                        status.visibility = android.view.View.GONE
                        input.visibility = android.view.View.GONE
                        emailField.visibility = android.view.View.VISIBLE
                        passField.visibility = android.view.View.VISIBLE
                        btnLogin.visibility = android.view.View.VISIBLE
                        btnConfirm.visibility = android.view.View.VISIBLE
                        hint.visibility = android.view.View.VISIBLE
                        wv.visibility = android.view.View.VISIBLE
                        dialog.window?.clearFlags(
                            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                        )
                        wv.requestFocusFromTouch()
                        wv.loadUrl(
                            "https://accounts.google.com/ServiceLogin?service=youtube" +
                                "&continue=https%3A%2F%2Fwww.youtube.com%2F"
                        )
                    }
            }
            dialog.show()
        }.onFailure {
            Toast.makeText(ctx, "تعذر فتح الإعدادات", Toast.LENGTH_SHORT).show()
        }
    }
}

@CloudstreamPlugin
class YouTubePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(YouTubeProvider())
        val prefs = context.getSharedPreferences(YtAuth.PREFS, Context.MODE_PRIVATE)
        YtAuth.loadFrom(prefs)
        openSettings = { ctx -> YtAuthUi.show(ctx, prefs) }
    }
}
