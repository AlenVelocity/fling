package dev.fling.app

import android.content.SharedPreferences
import java.lang.reflect.Proxy

/** What a phone keeps between launches, in memory. */
internal fun prefs(kept: MutableMap<String, Any?>): SharedPreferences {
    val loader = SharedPreferences::class.java.classLoader
    lateinit var editor: SharedPreferences.Editor
    editor = Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
        if (method.name.startsWith("put")) kept[args[0] as String] = args[1]
        if (method.name == "remove") kept -= args[0] as String
        if (method.name == "apply") null else editor
    } as SharedPreferences.Editor
    return Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
        when (method.name) {
            "edit" -> editor
            "getAll" -> kept.toMap()
            else -> kept[args[0] as String] ?: args[1]
        }
    } as SharedPreferences
}
