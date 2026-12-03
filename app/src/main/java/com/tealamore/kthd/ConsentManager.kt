package com.tealamore.kthd

import android.content.Context
import androidx.core.content.edit

object ConsentManager {
    private const val PREFS_NAME = "kthd_consent_prefs"
    private const val KEY_HAS_CONSENTED = "has_consented"
    private const val KEY_DATA_GENERATION = "data_generation"

    fun hasConsented(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_HAS_CONSENTED, false)
    }

    fun setConsented(context: Context, consented: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(KEY_HAS_CONSENTED, consented) }
    }

    /**
     * Changes every time the participant deletes their data. Work that started before a deletion
     * (e.g. a network call in flight) compares it before saving, so it can't bring deleted data
     * back.
     */
    fun dataGeneration(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_DATA_GENERATION, 0)
    }

    fun startNewDataGeneration(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit(commit = true) { putInt(KEY_DATA_GENERATION, dataGeneration(context) + 1) }
    }
}
