package com.movieboxin

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/**
 * Subtitle mode (v17 settings gear): volatile so the provider
 * reads it without a Context; persisted so it survives app
 * restarts (restored in load()). "dual" (default) is the v16
 * behavior: dual «الإنجليزية + العربية» first, then the
 * singles. "ar" = Arabic only, "en" = English only.
 */
object MovieBoxINSubs {
    @Volatile
    var mode: String = "dual"

    const val PREFS = "movieboxin_prefs"
    const val KEY = "sub_mode"

    fun loadFrom(prefs: SharedPreferences) {
        mode = prefs.getString(KEY, "dual")
            ?.takeIf { it == "ar" || it == "en" || it == "dual" } ?: "dual"
    }

    fun save(prefs: SharedPreferences, value: String) {
        mode = value
        prefs.edit().putString(KEY, value).apply()
    }
}

/** Code-built settings dialog (no resources): three modes. */
object MovieBoxINSubsUi {
    fun show(ctx: Context, prefs: SharedPreferences) {
        runCatching {
            val layout = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 32, 48, 8)
            }
            val hint = TextView(ctx).apply {
                text = "اختر الترجمة التي تظهر مع كل فيلم أو حلقة.\n" +
                    "«مزدوجة» هي الوضع الافتراضي: الإنجليزية + العربية معًا أولًا، ثم الإنجليزية، ثم العربية."
            }
            val group = RadioGroup(ctx).apply {
                orientation = RadioGroup.VERTICAL
            }
            val modes = listOf(
                "dual" to "الإنجليزية + العربية (مزدوجة)",
                "ar" to "العربية فقط",
                "en" to "الإنجليزية فقط"
            )
            val buttons = modes.map { (value, label) ->
                RadioButton(ctx).apply {
                    text = label
                    tag = value
                    isChecked = MovieBoxINSubs.mode == value
                }
            }
            buttons.forEach { group.addView(it) }
            layout.addView(hint)
            layout.addView(group)
            AlertDialog.Builder(ctx)
                .setTitle("إعدادات MovieBoxIN")
                .setView(layout)
                .setPositiveButton("حفظ") { _, _ ->
                    val checked = buttons.firstOrNull { it.isChecked }
                    val value = (checked?.tag as? String) ?: "dual"
                    MovieBoxINSubs.save(prefs, value)
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }
}

@CloudstreamPlugin
class MovieBoxINPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences(MovieBoxINSubs.PREFS, Context.MODE_PRIVATE)
        MovieBoxINSubs.loadFrom(prefs)
        openSettings = { ctx -> MovieBoxINSubsUi.show(ctx, prefs) }
        registerMainAPI(MovieBoxINProvider())
    }
}
