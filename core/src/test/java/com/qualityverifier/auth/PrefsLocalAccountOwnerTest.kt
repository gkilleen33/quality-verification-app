package com.qualityverifier.auth

import android.content.SharedPreferences
import com.qualityverifier.data.auth.LocalAccountGuard
import com.qualityverifier.data.auth.PrefsLocalAccountOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The record of whose data the phone holds, as it is kept on the phone (v0.7.2, release scope
 * row 76): what a deleted account writes, and what a new process reads back.
 *
 * LocalAccountGuardTest covers the rules with a stand-in record. This one uses the real
 * [PrefsLocalAccountOwner] over shared preferences held in memory, and a second instance
 * over the same preferences as the next start of the app.
 */
class PrefsLocalAccountOwnerTest {

    @Test
    fun `row 76 - an owed clear is on the phone for the next start, beside the owner`() {
        val disk = MemoryPrefs()
        PrefsLocalAccountOwner(disk).apply {
            record(ACCOUNT)
            assertFalse(clearOwed())
            oweClear()
        }

        // The process is killed here. The next start reads the same file.
        val restarted = PrefsLocalAccountOwner(disk)
        assertTrue(restarted.clearOwed())
        assertEquals(ACCOUNT, restarted.userId())
    }

    @Test
    fun `row 76 - forgetting takes the owner and the owed clear in one write`() {
        val disk = MemoryPrefs()
        val owner = PrefsLocalAccountOwner(disk).apply {
            record(ACCOUNT)
            oweClear()
        }
        val commitsBefore = disk.commits

        owner.forget()

        assertEquals("one write, so a kill leaves all of the record or none", 1, disk.commits - commitsBefore)
        val restarted = PrefsLocalAccountOwner(disk)
        assertNull(restarted.userId())
        assertFalse(restarted.clearOwed())
    }

    @Test
    fun `row 76 - a clear killed part-way is finished by the next start from the record on the phone`() {
        val disk = MemoryPrefs()
        PrefsLocalAccountOwner(disk).record(ACCOUNT)
        runCatching {
            LocalAccountGuard(PrefsLocalAccountOwner(disk)) { error("killed part-way") }.clearForDeletedAccount()
        }

        var clears = 0
        val restarted = LocalAccountGuard(PrefsLocalAccountOwner(disk)) { clears++ }
        assertTrue(restarted.finishOwedClear())

        assertEquals(1, clears)
        assertNull(PrefsLocalAccountOwner(disk).userId())
        assertFalse(PrefsLocalAccountOwner(disk).clearOwed())
    }

    @Test
    fun `an install from before v0_7_2 has no owed clear, and its owner reads as before`() {
        // The file an older build wrote holds the owner alone.
        val disk = MemoryPrefs()
        disk.edit().putString("user_id", ACCOUNT).commit()

        val owner = PrefsLocalAccountOwner(disk)

        assertEquals(ACCOUNT, owner.userId())
        assertFalse(owner.clearOwed())
    }

    /** Shared preferences in memory. A write reaches [values] only when committed or applied. */
    private class MemoryPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        var commits = 0

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?) = values[key] as String? ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) =
            values[key] as MutableSet<String>? ?: defValues
        override fun getInt(key: String?, defValue: Int) = values[key] as Int? ?: defValue
        override fun getLong(key: String?, defValue: Long) = values[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float) = values[key] as Float? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun contains(key: String?) = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val puts = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            private fun put(key: String?, value: Any?): SharedPreferences.Editor {
                if (key != null) puts[key] = value
                return this
            }
            override fun putString(key: String?, value: String?) = put(key, value)
            override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values)
            override fun putInt(key: String?, value: Int) = put(key, value)
            override fun putLong(key: String?, value: Long) = put(key, value)
            override fun putFloat(key: String?, value: Float) = put(key, value)
            override fun putBoolean(key: String?, value: Boolean) = put(key, value)
            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removals += key
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }
            override fun commit(): Boolean {
                if (clearAll) values.clear()
                removals.forEach(values::remove)
                values.putAll(puts)
                commits++
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }

    private companion object {
        const val ACCOUNT = "11111111-2222-3333-4444-555555555555"
    }
}
