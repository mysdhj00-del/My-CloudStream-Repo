package com.cimanow

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/**
 * CimaNow v11 manual-pass harvest (YouTube YtAuthUi pattern): the
 * background Cloudflare solve fails for cimanow.cc on the user's
 * phone (v8 DIAG: code=403 via=challenged-cool, «Just a moment...»),
 * so the settings gear opens the site in a FOREGROUND WebView.
 * Mohamed passes the check once himself; «تم — احفظ الجلسة» then
 * saves the cf_clearance cookie together with this WebView's exact
 * user-agent (clearance is UA+IP bound) into cimanow_prefs, and the
 * provider's plain fetches reuse both (via=manual). No password is
 * involved; nothing leaves the device.
 */
object CimaNowHarvestUi {
    private const val SITE = "https://cimanow.cc"
    // A catalog page (the landing / is marketing and may not carry
    // the same challenge); passing here clears the whole host.
    // v10: flat category shape (working-addon proven).
    private const val PASS_URL =
        "https://cimanow.cc/category/" +
            "%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D8%A7%D8%AC%D9%86%D8%A8%D9%8A%D8%A9/"

    fun show(ctx: Context, prefs: SharedPreferences) {
        runCatching {
            val layout = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 32, 48, 8)
            }
            val hasManual = prefs.getBoolean("cf_manual", false) &&
                !prefs.getString("cf_cookie", null).isNullOrBlank()
            val status = TextView(ctx).apply {
                text = if (hasManual) {
                    "الحالة: جلسة محفوظة ✓\nالإضافة تستخدم تجاوز التحقق الذي مررت به. " +
                        "إذا عادت بطاقات التشخيص، افتح الموقع هنا ومرّ بالتحقق مجددًا ثم احفظ."
                } else {
                    "الموقع يوقف الإضافة بتحقق Cloudflare. الصفحة تحت تفتح " +
                        "الآن: مرّ بالتحقق مرة واحدة بنفسك حتى تظهر الأفلام، " +
                        "وستُحفظ الجلسة تلقائيًا."
                }
            }
            layout.addView(status)

            val btnConfirm = Button(ctx).apply {
                text = "تم — احفظ الجلسة"
                visibility = android.view.View.VISIBLE
            }
            layout.addView(btnConfirm)
            val hint = TextView(ctx).apply {
                text = "انتظر حتى تظهر بوسترات الأفلام في الصفحة تحت — الحفظ تلقائي، أو اضغط «تم — احفظ الجلسة»."
                visibility = android.view.View.VISIBLE
            }
            layout.addView(hint)

            // One window throughout (YouTube lesson: a second dialog
            // loses IME/focus binding).
            val wv = WebView(ctx)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            @Suppress("DEPRECATION")
            wv.settings.databaseEnabled = true
            wv.settings.useWideViewPort = true
            wv.settings.loadWithOverviewMode = true
            // v11: chrome-compatible UA (strip «; wv»/«Version/4.0»
            // markers — mehdigm gateway lesson). The saved UA is
            // this exact string, so clearance replay matches.
            runCatching {
                val raw = WebSettings.getDefaultUserAgent(ctx)
                wv.settings.userAgentString = raw
                    .replace("; wv", "")
                    .replace(Regex("""Version/\d+\.\d+\s+"""), "")
                    .replace(Regex("""\s+"""), " ").trim()
            }
            wv.webChromeClient = WebChromeClient()
            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
            }
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.setOnTouchListener { v, _ ->
                (v as WebView).requestFocusFromTouch()
                false
            }
            wv.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1100
            )
            wv.visibility = android.view.View.VISIBLE
            layout.addView(wv)

            val dialog = AlertDialog.Builder(ctx)
                .setTitle("CimaNow — تجاوز التحقق")
                .setView(layout)
                .setPositiveButton("فتح الموقع", null)
                .setNeutralButton("حذف الجلسة") { _, _ ->
                    prefs.edit().remove("cf_cookie").remove("cf_cookie_ts")
                        .remove("cf_ua").remove("cf_manual").apply()
                    runCatching {
                        CookieManager.getInstance()
                            .removeAllCookies(null)
                    }
                    Toast.makeText(ctx, "تم حذف الجلسة", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("إغلاق", null)
                .create()

            var catalogRendered = false
            fun harvest(): Boolean {
                val cookie = runCatching {
                    CookieManager.getInstance().getCookie(SITE) ?: ""
                }.getOrDefault("")
                // v11 defect fix: a pass may set only session
                // cookies (no cf_clearance) — v10 refused to save
                // it forever. Catalog rendered + any cookie saves;
                // provider validates on first fetch and clears on
                // challenge.
                if (cookie.isBlank()) return false
                if (!cookie.contains("cf_clearance") &&
                    !catalogRendered
                ) return false
                prefs.edit()
                    .putString("cf_cookie", cookie)
                    .putLong("cf_cookie_ts", System.currentTimeMillis())
                    .putString("cf_ua", wv.settings.userAgentString)
                    .putBoolean("cf_manual", true)
                    .apply()
                return true
            }

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    // Auto-save once the catalog actually renders
                    // (title no longer the challenge page AND real
                    // catalog DOM present — v14: a landing page
                    // title alone could save a bogus session).
                    val title = view?.title.orEmpty()
                    if (url != null && url.startsWith(SITE) &&
                        !title.contains("Just a moment", true) &&
                        !title.contains("ستوب!")
                    ) {
                        view?.evaluateJavascript(
                            "!!document.querySelector(" +
                                "'div.owl-body,article,.pagination')"
                        ) { value ->
                            if (value == "true") {
                                catalogRendered = true
                                if (harvest()) {
                                    Toast.makeText(
                                        ctx,
                                        "تم حفظ الجلسة ✓ أعد فتح الإضافة",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    runCatching { dialog.dismiss() }
                                }
                            }
                        }
                    }
                }
            }

            btnConfirm.setOnClickListener {
                if (harvest()) {
                    Toast.makeText(
                        ctx, "تم حفظ الجلسة ✓ أعد فتح الإضافة",
                        Toast.LENGTH_LONG
                    ).show()
                    runCatching { dialog.dismiss() }
                } else {
                    Toast.makeText(
                        ctx,
                        "لم يكتمل التحقق بعد — أكمله في الصفحة حتى تظهر " +
                            "الأفلام، ثم اضغط هذا الزر مجددًا",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            dialog.setOnShowListener {
                dialog.window?.clearFlags(
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                )
                dialog.window?.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT
                )
                // v11: load immediately — gear tap is the only
                // tap before the check itself.
                wv.requestFocusFromTouch()
                wv.loadUrl(PASS_URL)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener {
                        wv.loadUrl(PASS_URL)
                    }
            }
            dialog.show()
        }.onFailure {
            Toast.makeText(ctx, "تعذر فتح الإعدادات", Toast.LENGTH_SHORT).show()
        }
    }
}

@CloudstreamPlugin
class CimaNowPlugin : Plugin() {
    override fun load(context: Context) {
        runCatching { registerMainAPI(CimaNowProvider()) }
        val prefs = context.getSharedPreferences(
            "cimanow_prefs", Context.MODE_PRIVATE
        )
        openSettings = { ctx -> CimaNowHarvestUi.show(ctx, prefs) }
    }
}
