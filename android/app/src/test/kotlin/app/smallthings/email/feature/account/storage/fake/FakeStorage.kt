package app.smallthings.email.feature.account.storage.fake

import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor

class FakeStorage(private val values: Map<String, String> = emptyMap()) : Storage {
    override fun isEmpty(): Boolean = values.isEmpty()

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun getAll(): Map<String, String> = values

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        values[key]?.toBoolean() ?: defValue

    override fun getInt(key: String, defValue: Int): Int =
        values[key]?.toIntOrNull() ?: defValue

    override fun getLong(key: String, defValue: Long): Long =
        values[key]?.toLongOrNull() ?: defValue

    override fun getString(key: String): String =
        values[key] ?: throw NoSuchElementException("No value for key $key")

    override fun getStringOrDefault(key: String, defValue: String): String =
        values[key] ?: defValue

    override fun getStringOrNull(key: String): String? = values[key]
}

class FakeStorageEditor : StorageEditor {
    val values = mutableMapOf<String, String?>()

    val removedKeys = mutableListOf<String>()

    override fun putBoolean(key: String, value: Boolean): StorageEditor {
        values[key] = value.toString()
        return this
    }

    override fun putInt(key: String, value: Int): StorageEditor {
        values[key] = value.toString()
        return this
    }

    override fun putLong(key: String, value: Long): StorageEditor {
        values[key] = value.toString()
        return this
    }

    override fun putString(key: String, value: String?): StorageEditor {
        values[key] = value
        return this
    }

    override fun remove(key: String): StorageEditor {
        values.remove(key)
        removedKeys.add(key)
        return this
    }

    override fun commit(): Boolean = true
}
