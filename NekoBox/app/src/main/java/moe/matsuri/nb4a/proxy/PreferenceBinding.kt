package moe.matsuri.nb4a.proxy

import androidx.preference.PreferenceDataStore
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.readableMessage

object Type {
    const val Text = 0
    const val TextToInt = 1
    const val Int = 2
    const val Bool = 3
}

class PreferenceBinding(
    val type: Int = Type.Text,
    var fieldName: String,
    var bean: Any? = null,
    var pf: PreferenceFragmentCompat? = null,
    private val cacheOverride: PreferenceDataStore? = null,
) {
    private val cache get() = cacheOverride ?: DataStore.profileCacheStore

    var cacheName = fieldName
    var disable = false

    fun readStringFromCache(): String {
        return cache.getString(cacheName, null) ?: ""
    }

    fun readBoolFromCache(): Boolean {
        return cache.getBoolean(cacheName, false)
    }

    fun readIntFromCache(): Int {
        return cache.getInt(cacheName, 0)
    }

    fun readStringToIntFromCache(): Int {
        val value = cache.getString(cacheName, null)?.toIntOrNull() ?: 0
//        Logs.d("readStringToIntFromCache $value $cacheName -> $fieldName")
        return value
    }

    private fun findField(target: Any): java.lang.reflect.Field? {
        try {
            return target.javaClass.getField(fieldName)
        } catch (_: NoSuchFieldException) {
            var cls: Class<*>? = target.javaClass
            while (cls != null) {
                try {
                    return cls.getDeclaredField(fieldName).apply { isAccessible = true }
                } catch (_: NoSuchFieldException) {
                    cls = cls.superclass
                }
            }
            return null
        }
    }

    fun fromCache() {
        if (disable) return
        val f = try {
            findField(bean!!) ?: run {
                Logs.d("binding no field: $fieldName")
                return
            }
        } catch (e: Exception) {
            Logs.d("binding no field: ${e.readableMessage}")
            return
        }
        when (type) {
            Type.Text -> f.set(bean, readStringFromCache())
            Type.TextToInt -> f.set(bean, readStringToIntFromCache())
            Type.Int -> f.set(bean, readIntFromCache())
            Type.Bool -> f.set(bean, readBoolFromCache())
        }
    }

    fun writeToCache() {
        if (disable) return
        val f = try {
            findField(bean!!) ?: return
        } catch (e: Exception) {
            Logs.d("binding no field: ${e.readableMessage}")
            return
        }
        val value = f.get(bean)
        when (type) {
            Type.Text -> {
                if (value is String) {
//                    Logs.d("writeToCache TEXT $value $cacheName -> $fieldName")
                    cache.putString(cacheName, value)
                }
            }
            Type.TextToInt -> {
                if (value is Int) {
//                    Logs.d("writeToCache TEXT2INT $value $cacheName -> $fieldName")
                    cache.putString(cacheName, value.toString())
                }
            }
            Type.Int -> {
                if (value is Int) {
                    cache.putInt(cacheName, value)
                }
            }
            Type.Bool -> {
                if (value is Boolean) {
                    cache.putBoolean(cacheName, value)
                }
            }
        }
    }

    val preference by lazy {
        pf!!.findPreference<Preference>(cacheName)!!
    }
}
