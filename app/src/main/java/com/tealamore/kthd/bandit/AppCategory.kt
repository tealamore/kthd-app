package com.tealamore.kthd.bandit

import android.content.pm.ApplicationInfo

/**
 * The `app_type` sent to the backend and used as a model feature: the app's Android category as a
 * stable name. (The category *title* is localized, so it can't be used for encoding.)
 */
object AppCategory {
    const val UNDEFINED = "UNDEFINED"

    fun name(category: Int): String = when (category) {
        ApplicationInfo.CATEGORY_GAME -> "GAME"
        ApplicationInfo.CATEGORY_AUDIO -> "AUDIO"
        ApplicationInfo.CATEGORY_VIDEO -> "VIDEO"
        ApplicationInfo.CATEGORY_IMAGE -> "IMAGE"
        ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL"
        ApplicationInfo.CATEGORY_NEWS -> "NEWS"
        ApplicationInfo.CATEGORY_MAPS -> "MAPS"
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "PRODUCTIVITY"
        ApplicationInfo.CATEGORY_ACCESSIBILITY -> "ACCESSIBILITY"
        else -> UNDEFINED
    }
}
