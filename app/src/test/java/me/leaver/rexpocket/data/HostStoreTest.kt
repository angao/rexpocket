package me.leaver.rexpocket.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostStoreTest {
    private var failSeal = false
    private var transientOpen = false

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
                transientOpen -> SecretBox.OpenResult.Transient
                cipher.startsWith("enc:") -> SecretBox.OpenResult.Ok(cipher.removePrefix("enc:"))
                else -> SecretBox.OpenResult.BadKey
            }
        },
    )

    private fun host(
        id: String,
        label: String = "Host $id",
        sshPassword: String = "",
    ) = SavedHost(
        id = id,
        label = label,
        host = "10.0.0.$id",
        port = 22,
        plaintext = true,
        sshPassword = sshPassword,
    )

    @Test
    fun terminalFontDefaultsToSystemAndPersists() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertEquals(SYSTEM_FONT, store.terminalFont())
        store.setTerminalFont("jetbrains-nerd")
        assertEquals("jetbrains-nerd", newStore(prefs).terminalFont())
    }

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
    fun corruptSshKeyJsonIsNotOverwritten() {
        val corrupt = "{broken"
        val prefs = FakeSharedPreferences(mutableMapOf("ssh_key" to corrupt))
        val store = newStore(prefs)

        assertNull(store.sshKey())
        assertFalse(store.setSshKey(SavedSshKey("Key", "priv")))
        assertFalse(store.setSshKey(null))
        assertEquals(corrupt, prefs.getString("ssh_key", null))
        assertEquals(0, prefs.applyCount)
    }

    @Test
    fun sealFailureAbortsWriteWithoutMutatingStore() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertTrue(store.upsert(host("1", sshPassword = "pw1")))
        assertTrue(store.setSshKey(SavedSshKey("Key 1", "pk1")))

        val hostsRaw = prefs.getString("hosts", null)
        val keyRaw = prefs.getString("ssh_key", null)
        val appliesBefore = prefs.applyCount

        failSeal = true
        assertFalse(store.upsert(host("2", sshPassword = "pw2")))
        assertFalse(store.setSshKey(SavedSshKey("Key 2", "pk2")))

        assertEquals(hostsRaw, prefs.getString("hosts", null))
        assertEquals(keyRaw, prefs.getString("ssh_key", null))
        assertEquals(appliesBefore, prefs.applyCount)
        assertEquals(listOf("1"), store.list().map { it.id })
        assertEquals(SavedSshKey("Key 1", "pk1"), store.sshKey())
    }

    @Test
    fun sshKeySavesReloadsAndClears() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertNull(store.sshKey())

        val key = SavedSshKey("Primary", "pk1", "pass1")
        assertTrue(store.setSshKey(key))
        assertEquals(key, store.sshKey())
        assertEquals(key, newStore(prefs).sshKey())

        assertTrue(store.setSshKey(null))
        assertNull(store.sshKey())
        assertFalse(prefs.contains("ssh_key"))
        assertNull(newStore(prefs).sshKey())
    }

    @Test
    fun transientKeystoreErrorProtectsHostPasswordAndSshKey() {
        val prefs = FakeSharedPreferences()
        val seed = newStore(prefs)
        assertTrue(seed.upsert(host("1", sshPassword = "pw1")))
        assertTrue(seed.setSshKey(SavedSshKey("Primary", "pk1")))
        val keyRaw = prefs.getString("ssh_key", null)

        transientOpen = true
        val store = newStore(prefs)
        assertEquals("", store.list().single().sshPassword)
        assertNull(store.sshKey())
        assertFalse(store.setSshKey(SavedSshKey("Other", "pk2")))
        assertFalse(store.setSshKey(null))
        assertEquals(keyRaw, prefs.getString("ssh_key", null))

        // Saving another host while keystore is transiently failing preserves host 1's ciphertext.
        assertTrue(store.upsert(host("2")))

        transientOpen = false
        val recovered = newStore(prefs)
        assertEquals("pw1", recovered.list().first { it.id == "1" }.sshPassword)
        assertEquals(SavedSshKey("Primary", "pk1"), recovered.sshKey())
    }

    @Test
    fun badKeySecretsAreTreatedAsMissingAndNotRetained() {
        val prefs = FakeSharedPreferences(
            mutableMapOf(
                "hosts" to """[{"id":"1","label":"H","host":"10.0.0.1","port":22,"plaintext":true,"sshPassword":"bad-cipher"}]""",
                "ssh_key" to """{"label":"Old","privateKey":"bad-cipher","passphrase":""}""",
            ),
        )
        val store = newStore(prefs)
        assertEquals("", store.list().single().sshPassword)
        assertNull(store.sshKey())

        assertTrue(store.upsert(host("1", label = "Renamed", sshPassword = "")))
        assertFalse(prefs.getString("hosts", "").orEmpty().contains("bad-cipher"))

        val replacement = SavedSshKey("New", "pk2")
        assertTrue(store.setSshKey(replacement))
        assertEquals(replacement, newStore(prefs).sshKey())
    }

    @Test
    fun blankSshPrivateKeyIsRejectedWithoutDivergingCache() {
        val prefs = FakeSharedPreferences()
        val store = newStore(prefs)
        assertFalse(store.setSshKey(SavedSshKey("Blank", "   ")))
        assertNull(store.sshKey())
        assertEquals(0, prefs.applyCount)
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
