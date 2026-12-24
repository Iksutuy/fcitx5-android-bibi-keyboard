/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings

import org.fcitx.fcitx5.android.core.RawConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FcitxRawConfigStoreTest {

    @Test
    fun readsDefaultsWhenOptionsAreMissing() {
        val store = FcitxRawConfigStore(RawConfig("Fuzzy", arrayOf()))

        assertFalse(store.getBoolean("L_N", false))
        assertTrue(store.getBoolean("L_N", true))
        assertEquals(7, store.getInt("PageSize", 7))
        assertEquals("fallback", store.getString("Scheme", "fallback"))
    }

    @Test
    fun writesCreateMissingOptionsInsteadOfCrashing() {
        val fuzzy = RawConfig("Fuzzy", arrayOf())
        val store = FcitxRawConfigStore(fuzzy)

        store.putBoolean("L_N", true)
        store.putInt("PageSize", 9)
        store.putString("Scheme", "abc")

        assertEquals("True", fuzzy["L_N"].value)
        assertEquals("9", fuzzy["PageSize"].value)
        assertEquals("abc", fuzzy["Scheme"].value)
        assertTrue(store.getBoolean("L_N", false))
    }

    @Test
    fun existingValuesStillRoundTrip() {
        val fuzzy = RawConfig("Fuzzy", arrayOf(RawConfig("L_N", "True")))
        val store = FcitxRawConfigStore(fuzzy)

        assertTrue(store.getBoolean("L_N", false))
        store.putBoolean("L_N", false)

        assertEquals("False", fuzzy["L_N"].value)
        assertFalse(store.getBoolean("L_N", true))
    }
}
