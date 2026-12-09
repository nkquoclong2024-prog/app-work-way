package com.wordway.android.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import com.wordway.android.MainActivity
import com.wordway.android.R
import com.wordway.android.ui.formatSenseAndPhonetic
import com.wordway.shared.core.moments.WidgetMomentSnapshot

/**
 * SharedPreferences bridge caching the latest Circle-friend `WidgetMomentSnapshot`
 * sourced exclusively from KMP `moments_cache` (F-74, EC-39).
 */
object WordwayMomentWidgetStore {
    private const val PREFS_NAME = "wordway_moment_widget_cache"
    private const val KEY_MOMENT_ID = "moment_id"
    private const val KEY_SENDER = "sender_display_name"
    private const val KEY_TERM = "term"
    private const val KEY_SENSE = "sense"
    private const val KEY_PHONETIC = "phonetic"
    private const val KEY_DEEP_LINK = "deep_link_uri"

    fun syncAndNotify(
        context: Context,
        snapshot: WidgetMomentSnapshot?,
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (snapshot == null) {
                clear()
            } else {
                putString(KEY_MOMENT_ID, snapshot.momentId)
                putString(KEY_SENDER, snapshot.senderDisplayName)
                putString(KEY_TERM, snapshot.term)
                putString(KEY_SENSE, snapshot.sense)
                putString(KEY_PHONETIC, snapshot.phonetic)
                putString(KEY_DEEP_LINK, snapshot.deepLinkUri)
            }
            apply()
        }

        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, WordwayMomentWidgetProvider::class.java))
        if (ids.isNotEmpty()) {
            WordwayMomentWidgetProvider.updateWidgets(context, manager, ids)
        }
    }

    internal fun readCachedTitleAndBody(context: Context): WidgetDisplayData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val momentId = prefs.getString(KEY_MOMENT_ID, null) ?: return null
        val term = prefs.getString(KEY_TERM, null) ?: return null
        return WidgetDisplayData(
            momentId = momentId,
            senderDisplayName = prefs.getString(KEY_SENDER, "") ?: "",
            term = term,
            sense = prefs.getString(KEY_SENSE, "") ?: "",
            phonetic = prefs.getString(KEY_PHONETIC, "") ?: "",
            deepLinkUri =
                prefs.getString(KEY_DEEP_LINK, "wordway://moments/$momentId")
                    ?: "wordway://moments/$momentId",
        )
    }
}

internal data class WidgetDisplayData(
    val momentId: String,
    val senderDisplayName: String,
    val term: String,
    val sense: String,
    val phonetic: String,
    val deepLinkUri: String,
)

/**
 * Android home-screen Moment widget (F-74, EC-39).
 * Renders the latest DirectMoment from Circle friends only and deep-links to Wordway Moments.
 */
class WordwayMomentWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        internal fun updateWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
        ) {
            val cached = WordwayMomentWidgetStore.readCachedTitleAndBody(context)
            appWidgetIds.forEach { widgetId ->
                val views = RemoteViews(context.packageName, R.layout.widget_wordway_moment)
                if (cached != null) {
                    views.setTextViewText(
                        R.id.widget_sender,
                        cached.senderDisplayName.trim().takeIf { it.isNotEmpty() }?.let { "Từ $it" }
                            ?: "Wordway Moments",
                    )
                    views.setTextViewText(R.id.widget_term, cached.term)
                    views.setTextViewText(
                        R.id.widget_sense,
                        formatSenseAndPhonetic(cached.sense, cached.phonetic),
                    )
                } else {
                    views.setTextViewText(R.id.widget_sender, "Wordway Moments")
                    views.setTextViewText(R.id.widget_term, "Chưa có Moment mới")
                    views.setTextViewText(
                        R.id.widget_sense,
                        "Kết bạn trong Vòng bạn bè (tối đa 20 bạn) để nhận thẻ.",
                    )
                }

                val launchIntent =
                    Intent(context, MainActivity::class.java).apply {
                        action = Intent.ACTION_VIEW
                        data = Uri.parse(cached?.deepLinkUri ?: "wordway://moments")
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                val pendingIntent =
                    PendingIntent.getActivity(
                        context,
                        widgetId,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }
    }
}
