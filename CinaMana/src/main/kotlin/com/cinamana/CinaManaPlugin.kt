package com.cinamana

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/**
 * Subtitle mode gear (v8, user order 2026-11-30: «أضف ترس الترجمة»):
 * three options — Arabic, English, or Arabic + English merged.
 * Volatile so the provider reads it without a Context; persisted so
 * it survives app restarts (restored in load()).
 * v9: the gear sets only which track is FIRST (the player's
 * default); emitSubs now offers ALL three modes in the PLAYER
 * menu, because Sozo shows no plugin settings gear — the choice
 * must live in the player. Same shape as Goojara's proven gear.
 */
object CinaManaSubs {
    @Volatile
    var mode: String = "dual"

    const val PREFS = "cinamana_prefs"
    const val KEY = "sub_mode"

    val MODES = arrayOf("ar", "en", "dual")
    val LABELS = arrayOf("العربية", "الإنجليزية", "العربية + الإنجليزية")

    fun loadFrom(prefs: SharedPreferences) {
        val saved = prefs.getString(KEY, "dual") ?: "dual"
        mode = if (saved in MODES) saved else "dual"
    }

    fun save(prefs: SharedPreferences, value: String) {
        mode = if (value in MODES) value else "dual"
        prefs.edit().putString(KEY, mode).apply()
    }
}

/** Code-built settings dialog (no resources): single-choice list. */
object CinaManaSubsUi {
    fun show(ctx: Context, prefs: SharedPreferences) {
        runCatching {
            val current = CinaManaSubs.MODES.indexOf(CinaManaSubs.mode).takeIf { it >= 0 } ?: 2
            var selected = current
            AlertDialog.Builder(ctx)
                .setTitle("إعدادات CinaMana — الترجمة")
                .setMessage("اختر الترجمة التي تظهر عند تشغيل الفيلم أو الحلقة. يبحث الترس عن ترجمة مطابقة من مصدر مجاني بدون مفتاح.")
                .setSingleChoiceItems(CinaManaSubs.LABELS, current) { _, which ->
                    selected = which
                }
                .setPositiveButton("حفظ") { _, _ ->
                    CinaManaSubs.save(prefs, CinaManaSubs.MODES[selected])
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }
}

@CloudstreamPlugin
class CinaManaPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences(CinaManaSubs.PREFS, Context.MODE_PRIVATE)
        CinaManaSubs.loadFrom(prefs)
        openSettings = { ctx -> CinaManaSubsUi.show(ctx, prefs) }
        registerMainAPI(CinaManaProvider(context))
    }
}
