package com.example.powerwatchviewer

import android.content.Context
import org.json.JSONObject

class LocationStore(context: Context) {
    private val vault=Vault(context)
    fun value(): JSONObject = runCatching { JSONObject(vault.get("location")) }.getOrElse {
        JSONObject().put("city","Київ").put("street",BuildConfig.DEFAULT_STREET).put("house",BuildConfig.DEFAULT_HOUSE).put("group",BuildConfig.DEFAULT_GROUP)
    }
    fun label(): String = value().let { listOf("Київ",it.optString("street"),it.optString("house")).filter(String::isNotBlank).joinToString(", ") }
    fun save(group: String,street: String,house: String) { vault.put("location",JSONObject().put("city","Київ").put("street",street).put("house",house).put("group",group).toString()) }
}
