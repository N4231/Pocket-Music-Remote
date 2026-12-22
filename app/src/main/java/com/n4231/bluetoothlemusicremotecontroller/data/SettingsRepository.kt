package com.n4231.bluetoothlemusicremotecontroller.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.n4231.bluetoothlemusicremotecontroller.ble.BleConstants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException

private val Context.pocketTuneDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_tune_settings"
)

enum class AppRole {
    CONTROLLER,
    RECEIVER;

    companion object {
        fun fromString(raw: String?): AppRole {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CONTROLLER
        }
    }
}

@Serializable
data class RegisteredDevice(
    val address: String,
    val name: String,
    val lastConnectedAt: Long = 0L
)

data class SettingsSnapshot(
    val role: AppRole = AppRole.CONTROLLER,
    val lastConnectedMac: String = "",
    val lastConnectedName: String = "",
    val registeredDevices: List<RegisteredDevice> = emptyList(),
    val autoConnect: Boolean = true,
    val receiverServiceEnabled: Boolean = true,
    val autoStartOnBoot: Boolean = true,
    val onboardingCompleted: Boolean = false,
    val reconnectTipDismissed: Boolean = false
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val APP_ROLE = stringPreferencesKey("app_role")
        val LAST_CONNECTED_MAC = stringPreferencesKey("last_connected_mac")
        val LAST_CONNECTED_NAME = stringPreferencesKey("last_connected_name")
        val REGISTERED_DEVICES_JSON = stringPreferencesKey("registered_devices_json")
        val AUTO_CONNECT = booleanPreferencesKey("auto_connect")
        val RECEIVER_SERVICE_ENABLED = booleanPreferencesKey("receiver_service_enabled")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val RECONNECT_TIP_DISMISSED = booleanPreferencesKey("reconnect_tip_dismissed")
    }

    private val registeredListSerializer = ListSerializer(RegisteredDevice.serializer())

    val settingsFlow: Flow<SettingsSnapshot> = context.pocketTuneDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val lastMac = prefs[Keys.LAST_CONNECTED_MAC] ?: ""
            val lastName = prefs[Keys.LAST_CONNECTED_NAME] ?: ""
            val decodedList = decodeRegisteredDevices(prefs[Keys.REGISTERED_DEVICES_JSON])
            val resolvedDevices = if (decodedList.isEmpty() && lastMac.isNotBlank()) {
                listOf(
                    RegisteredDevice(
                        address = lastMac,
                        name = lastName.ifBlank { lastMac },
                        lastConnectedAt = 0L
                    )
                )
            } else {
                decodedList
            }

            SettingsSnapshot(
                role = AppRole.fromString(prefs[Keys.APP_ROLE]),
                lastConnectedMac = lastMac,
                lastConnectedName = lastName,
                registeredDevices = resolvedDevices,
                autoConnect = prefs[Keys.AUTO_CONNECT] ?: true,
                receiverServiceEnabled = prefs[Keys.RECEIVER_SERVICE_ENABLED] ?: true,
                autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: true,
                onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
                reconnectTipDismissed = prefs[Keys.RECONNECT_TIP_DISMISSED] ?: false
            )
        }

    suspend fun getSnapshot(): SettingsSnapshot = settingsFlow.first()

    suspend fun setRole(role: AppRole) {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.APP_ROLE] = role.name
        }
    }

    suspend fun setLastConnectedDevice(mac: String, name: String) {
        if (mac.isBlank()) return
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.LAST_CONNECTED_MAC] = mac
            if (name.isNotBlank()) {
                prefs[Keys.LAST_CONNECTED_NAME] = name
            }
            val current = decodeRegisteredDevices(prefs[Keys.REGISTERED_DEVICES_JSON]).toMutableList()
            val updated = upsertInList(current, mac, name)
            prefs[Keys.REGISTERED_DEVICES_JSON] =
                BleConstants.json.encodeToString(registeredListSerializer, updated)
        }
    }

    suspend fun upsertRegisteredDevice(mac: String, name: String) {
        if (mac.isBlank()) return
        context.pocketTuneDataStore.edit { prefs ->
            val current = decodeRegisteredDevices(prefs[Keys.REGISTERED_DEVICES_JSON]).toMutableList()
            val updated = upsertInList(current, mac, name)
            prefs[Keys.REGISTERED_DEVICES_JSON] =
                BleConstants.json.encodeToString(registeredListSerializer, updated)
        }
    }

    suspend fun removeRegisteredDevice(mac: String) {
        if (mac.isBlank()) return
        context.pocketTuneDataStore.edit { prefs ->
            val current = decodeRegisteredDevices(prefs[Keys.REGISTERED_DEVICES_JSON])
            val remaining = current.filterNot { it.address.equals(mac, ignoreCase = true) }
            prefs[Keys.REGISTERED_DEVICES_JSON] =
                BleConstants.json.encodeToString(registeredListSerializer, remaining)
            if (prefs[Keys.LAST_CONNECTED_MAC].equals(mac, ignoreCase = true)) {
                prefs[Keys.LAST_CONNECTED_MAC] = ""
                prefs[Keys.LAST_CONNECTED_NAME] = ""
            }
        }
    }

    suspend fun clearLastConnectedDevice() {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.LAST_CONNECTED_MAC] = ""
            prefs[Keys.LAST_CONNECTED_NAME] = ""
        }
    }

    suspend fun setAutoConnect(enabled: Boolean) {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.AUTO_CONNECT] = enabled
        }
    }

    suspend fun setReceiverServiceEnabled(enabled: Boolean) {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.RECEIVER_SERVICE_ENABLED] = enabled
        }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.AUTO_START_ON_BOOT] = enabled
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED] = completed
        }
    }

    suspend fun setReconnectTipDismissed(dismissed: Boolean) {
        context.pocketTuneDataStore.edit { prefs ->
            prefs[Keys.RECONNECT_TIP_DISMISSED] = dismissed
        }
    }

    private fun decodeRegisteredDevices(raw: String?): List<RegisteredDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            BleConstants.json.decodeFromString(registeredListSerializer, raw)
                .sortedByDescending { it.lastConnectedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun upsertInList(
        list: MutableList<RegisteredDevice>,
        mac: String,
        name: String
    ): List<RegisteredDevice> {
        val existingIndex = list.indexOfFirst { it.address.equals(mac, ignoreCase = true) }
        val resolvedName = name.ifBlank {
            if (existingIndex >= 0) list[existingIndex].name else mac
        }
        val entry = RegisteredDevice(
            address = mac,
            name = resolvedName,
            lastConnectedAt = System.currentTimeMillis()
        )
        if (existingIndex >= 0) {
            list[existingIndex] = entry
        } else {
            list.add(entry)
        }
        return list.sortedByDescending { it.lastConnectedAt }
    }
}
