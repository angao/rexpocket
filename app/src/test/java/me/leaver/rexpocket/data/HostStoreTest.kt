package me.leaver.rexpocket.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostStoreTest {
    private var failSeal = false

    private fun newStore(
        prefs: FakeSharedPreferences = FakeSharedPreferences(),
        statePrefs: FakeSharedPreferences = FakeSharedPreferences(),
    ): HostStore = HostStore(
        prefs = prefs,
        statePrefs = statePrefs,
        sealSecret = { plain ->
            when {
                plain.isEmpty() -> ""
                failSeal -> null
                else -> "enc:$plain"
            }
        },
        openSecret = { cipher ->
            when {
                cipher.isEmpty() -> SecretBox.OpenResult.Ok("")
                cipher.startsWith("enc:") -> SecretBox.OpenResult.Ok(cipher.removePrefix("enc:"))
                else -> SecretBox.OpenResult.BadKey
            }
        },
    )

    private fun host(
        id: String,
        sshKeyId: String = "",
        sshPassword: String = "",
    ) = SavedHost(
        id = id,
        label = "Host $id",
        host = "10.0.0.$id",
        port = 22,
        plaintext = true,
        sshKeyId = sshKeyId,
        sshPassword = sshPassword,
    )

    @Test
    fun corruptHostsJsonIsNotOverwritten() {
        val corrupt = "{not-valid-json"
        val prefs = FakeSharedPreferences(mutableMapOf("hosts" to corrupt))
        val store = newStore(prefs)

        assertTrue(store.list().isEmpty())
        assertFalse(store.upsert(host("1")))
        assertFalse(store.delete("1"))
        assertEquals(corrupt, prefs.getString("hosts", null))
        assertEquals(0, prefs.applyCount)

        // Also refuse when writing without an earlier list() call.
        val fresh = newStore(prefs)
        assertFalse(fresh.upsert(host("2")))
        assertEquals(corrupt, prefs.getString("hosts", null))
        assertEquals(0, prefs.applyCount)
    }

    @Test
    fun corruptSshKeysJsonIsNotOverwritten() {
        val corrupt = "[broken"
        val prefs = FakeSharedPreferences(mutableMapOf("ssh_keys" to corrupt))
        val store = newStore(prefs)

        assertTrue(store.sshKeys().isEmpty())
        assertFalse(store.setSshKeys(listOf(SavedSshKey("k1", "Key", "priv"))))
        assertFalse(store.deleteSshKey("k1"))
        assertEquals(corrupt, prefs.getString("ssh_keys", null))
        assertEquals(0, prefs.applyCount)
    }

    @Test
    fun sealFailureAbortsWriteWithoutMutatingStore() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertTrue(store.upsert(host("1", sshPassword = "pw1")))
        assertTrue(store.setSshKeys(listOf(SavedSshKey("k1", "Key 1", "pk1"))))

        val hostsRaw = prefs.getString("hosts", null)
        val keysRaw = prefs.getString("ssh_keys", null)
        val appliesBefore = prefs.applyCount

        failSeal = true
        assertFalse(store.upsert(host("2", sshPassword = "pw2")))
        assertFalse(store.setSshKeys(listOf(SavedSshKey("k1", "Key 1", "pk1"), SavedSshKey("k2", "Key 2", "pk2"))))

        assertEquals(hostsRaw, prefs.getString("hosts", null))
        assertEquals(keysRaw, prefs.getString("ssh_keys", null))
        assertEquals(appliesBefore, prefs.applyCount)
        assertEquals(listOf("1"), store.list().map { it.id })
        assertEquals(listOf("k1"), store.sshKeys().map { it.id })
    }

    @Test
    fun deleteSshKeyIsAtomicWhenHostsWriteFails() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertTrue(store.setSshKeys(listOf(SavedSshKey("k1", "Key 1", "pk1"))))
        assertTrue(store.upsert(host("1", sshKeyId = "k1", sshPassword = "pw1")))

        // Corrupt persisted hosts after caching so deleteSshKey sees the referencing host
        // and then fails during prepareHostsWriteLocked.
        prefs.putRaw("hosts", "{corrupt")
        val keysBefore = prefs.getString("ssh_keys", null)
        val appliesBefore = prefs.applyCount

        assertFalse(store.deleteSshKey("k1"))
        assertEquals(keysBefore, prefs.getString("ssh_keys", null))
        assertEquals(appliesBefore, prefs.applyCount)
        assertEquals(listOf("k1"), store.sshKeys().map { it.id })
        assertEquals("k1", store.list().single().sshKeyId)
    }

    @Test
    fun deleteSshKeyRefusesWhenUncachedHostsAreCorrupt() {
        val prefs = FakeSharedPreferences()
        val seed = newStore(prefs)
        assertTrue(seed.setSshKeys(listOf(SavedSshKey("k1", "Key 1", "pk1"))))
        prefs.putRaw("hosts", "{corrupt")
        val keysBefore = prefs.getString("ssh_keys", null)
        val appliesBefore = prefs.applyCount

        val fresh = newStore(prefs)
        assertFalse(fresh.deleteSshKey("k1"))
        assertEquals(keysBefore, prefs.getString("ssh_keys", null))
        assertEquals(appliesBefore, prefs.applyCount)
        assertEquals(listOf("k1"), fresh.sshKeys().map { it.id })
    }

    @Test
    fun deleteSshKeyCommitsKeysAndHostsInSingleApply() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertTrue(
            store.setSshKeys(
                listOf(
                    SavedSshKey("k1", "Key 1", "pk1"),
                    SavedSshKey("k2", "Key 2", "pk2"),
                ),
            ),
        )
        assertTrue(store.upsert(host("1", sshKeyId = "k1")))
        assertTrue(store.upsert(host("2", sshKeyId = "k2")))

        val batchesBefore = prefs.appliedBatches.size
        assertTrue(store.deleteSshKey("k1"))

        assertEquals(batchesBefore + 1, prefs.appliedBatches.size)
        assertEquals(setOf("ssh_keys", "hosts"), prefs.appliedBatches.last())
        assertEquals(listOf("k2"), store.sshKeys().map { it.id })
        assertEquals("", store.list().first { it.id == "1" }.sshKeyId)
        assertEquals("k2", store.list().first { it.id == "2" }.sshKeyId)

        // Confirm persisted state matches when reloaded in a fresh store.
        val reloaded = newStore(prefs)
        assertEquals(listOf("k2"), reloaded.sshKeys().map { it.id })
        assertEquals("", reloaded.list().first { it.id == "1" }.sshKeyId)
        assertEquals("k2", reloaded.list().first { it.id == "2" }.sshKeyId)
    }
}

internal class FakeSharedPreferences(
    private val values: MutableMap<String, Any?> = HashMap(),
) : SharedPreferences {
    val appliedBatches = mutableListOf<Set<String>>()
    val applyCount: Int get() = synchronized(this) { appliedBatches.size }

    @Synchronized
    fun putRaw(key: String, value: Any?) {
        if (value == null) values.remove(key) else values[key] = value
    }

    @Synchronized
    override fun getAll(): MutableMap<String, *> = HashMap(values)

    @Synchronized
    override fun getString(key: String?, defValue: String?): String? =
        (if (key != null && values.containsKey(key)) values[key] as? String else defValue)

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        if (key == null || !values.containsKey(key)) return defValues?.let(::HashSet)
        return (values[key] as? Set<String>)?.let { HashSet(it) }
    }

    @Synchronized
    override fun getInt(key: String?, defValue: Int): Int =
        (if (key != null) values[key] as? Int else null) ?: defValue

    @Synchronized
    override fun getLong(key: String?, defValue: Long): Long =
        (if (key != null) values[key] as? Long else null) ?: defValue

    @Synchronized
    override fun getFloat(key: String?, defValue: Float): Float =
        (if (key != null) values[key] as? Float else null) ?: defValue

    @Synchronized
    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        (if (key != null) values[key] as? Boolean else null) ?: defValue

    @Synchronized
    override fun contains(key: String?): Boolean = key != null && values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private var clear = false
        private val pending = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor =
            put(key, values?.let(::HashSet))
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = put(key, value)
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = put(key, value)
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = put(key, value)
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = put(key, value)

        private fun put(key: String?, value: Any?): SharedPreferences.Editor {
            if (key != null) {
                if (value == null) {
                    removals.add(key)
                    pending.remove(key)
                } else {
                    pending[key] = value
                    removals.remove(key)
                }
            }
            return this
        }

        override fun remove(key: String?): SharedPreferences.Editor {
            if (key != null) {
                removals.add(key)
                pending.remove(key)
            }
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            clear = true
            return this
        }

        override fun commit(): Boolean {
            flush()
            return true
        }

        override fun apply() {
            flush()
        }

        private fun flush() = synchronized(this@FakeSharedPreferences) {
            val touched = HashSet<String>()
            if (clear) {
                touched.addAll(values.keys)
                values.clear()
            }
            for (k in removals) {
                values.remove(k)
                touched.add(k)
            }
            for ((k, v) in pending) {
                values[k] = v
                touched.add(k)
            }
            appliedBatches.add(touched)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
