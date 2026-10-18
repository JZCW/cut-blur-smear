package com.upo.cbs

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.RemoteViews
import kotlin.math.max
import kotlin.math.min

class DesktopImageWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateWidget(context, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        updateWidget(context, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        appWidgetIds.forEach { WidgetImageStore.delete(context, it) }
    }

    companion object {
        private const val MAX_BITMAP_EDGE = 512

        fun updateWidget(context: Context, widgetId: Int) {
            val manager = AppWidgetManager.getInstance(context)
            val views = RemoteViews(context.packageName, R.layout.widget_desktop_image)
            val imageFile = WidgetImageStore.imageFile(context, widgetId)
            val bitmap = if (imageFile.isFile) {
                decodeForWidget(context, imageFile, manager.getAppWidgetOptions(widgetId))
            } else {
                null
            }

            if (bitmap == null) {
                views.setViewVisibility(R.id.widgetImage, android.view.View.GONE)
                views.setViewVisibility(R.id.widgetEmpty, android.view.View.VISIBLE)
            } else {
                views.setImageViewBitmap(R.id.widgetImage, bitmap)
                views.setViewVisibility(R.id.widgetImage, android.view.View.VISIBLE)
                views.setViewVisibility(R.id.widgetEmpty, android.view.View.GONE)
            }

            views.setOnClickPendingIntent(R.id.widgetRoot, null)
            if (!WidgetImageStore.isLocked(context, widgetId)) {
                val intent = if (bitmap == null) {
                    Intent(context, WidgetConfigureActivity::class.java)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                } else {
                    Intent(context, EditActivity::class.java)
                        .putExtra(EditActivity.EXTRA_WIDGET_ID, widgetId)
                }
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    widgetId,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widgetRoot, pendingIntent)
            }

            manager.updateAppWidget(widgetId, views)
        }

        private fun decodeForWidget(context: Context, file: java.io.File, options: Bundle): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val density = context.resources.displayMetrics.density
            val widthDp = max(
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
            ).takeIf { it > 0 } ?: 180
            val heightDp = max(
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            ).takeIf { it > 0 } ?: 180
            val targetWidth = min((widthDp * density).toInt(), MAX_BITMAP_EDGE).coerceAtLeast(1)
            val targetHeight = min((heightDp * density).toInt(), MAX_BITMAP_EDGE).coerceAtLeast(1)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > targetWidth * 2 ||
                bounds.outHeight / sampleSize > targetHeight * 2
            ) {
                sampleSize *= 2
            }

            return BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            )
        }
    }
}