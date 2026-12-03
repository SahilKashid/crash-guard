package dev.sahilkashid.crashguard.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.sahilkashid.crashguard.detection.AlertDefaults
import dev.sahilkashid.crashguard.detection.Sensitivity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.store

    val settings: Flow<Settings> = store.data.map { p ->
        val d = Settings()
        Settings(
            contacts = ContactsCodec.decode(p[CONTACTS]),
            callNumber = p[CALL_NUMBER] ?: d.callNumber,
            countdownSeconds = AlertDefaults.clampCountdown(p[COUNTDOWN] ?: d.countdownSeconds),
            sensitivity = p[SENSITIVITY]?.let(Sensitivity::parse) ?: d.sensitivity,
            soundDetection = p[SOUND] ?: d.soundDetection,
            autoStart = p[AUTO_START] ?: d.autoStart,
            tripWatcher = p[TRIP_WATCHER] ?: d.tripWatcher,
            callRounds = (p[ROUNDS] ?: d.callRounds).coerceIn(1, 5),
            finalCall = p[FINAL_CALL] ?: d.finalCall,
            carBtAddress = p[CAR_BT_ADDRESS] ?: d.carBtAddress,
            carBtName = p[CAR_BT_NAME] ?: d.carBtName,
        )
    }

    suspend fun current(): Settings = settings.first()

    suspend fun addContact(contact: EmergencyContact) = store.edit { p ->
        p[CONTACTS] = ContactsCodec.encode(ContactsCodec.add(ContactsCodec.decode(p[CONTACTS]), contact))
    }

    suspend fun removeContact(contact: EmergencyContact) = store.edit { p ->
        p[CONTACTS] = ContactsCodec.encode(ContactsCodec.decode(p[CONTACTS]) - contact)
    }

    suspend fun moveContact(from: Int, to: Int) = store.edit { p ->
        p[CONTACTS] = ContactsCodec.encode(ContactsCodec.move(ContactsCodec.decode(p[CONTACTS]), from, to))
    }

    suspend fun setRounds(value: Int) = store.edit { it[ROUNDS] = value.coerceIn(1, 5) }
    suspend fun setFinalCall(value: Boolean) = store.edit { it[FINAL_CALL] = value }

    suspend fun setCallNumber(value: String) = store.edit { it[CALL_NUMBER] = value.trim() }
    suspend fun setCountdown(value: Int) = store.edit { it[COUNTDOWN] = AlertDefaults.clampCountdown(value) }
    suspend fun setSensitivity(value: Sensitivity) = store.edit { it[SENSITIVITY] = value.name }
    suspend fun setSound(value: Boolean) = store.edit { it[SOUND] = value }
    suspend fun setAutoStart(value: Boolean) = store.edit { it[AUTO_START] = value }
    suspend fun setTripWatcher(value: Boolean) = store.edit { it[TRIP_WATCHER] = value }
    suspend fun setCarBluetooth(name: String, address: String) = store.edit { it[CAR_BT_NAME] = name; it[CAR_BT_ADDRESS] = address }

    /** Restores detection and alert defaults. Contacts stay. */
    suspend fun resetTuning() = store.edit {
        it.remove(CALL_NUMBER); it.remove(COUNTDOWN); it.remove(SENSITIVITY); it.remove(ROUNDS); it.remove(FINAL_CALL); it.remove(SOUND)
    }

    private companion object {
        val CONTACTS = stringPreferencesKey("contacts")
        val CALL_NUMBER = stringPreferencesKey("call_number")
        val COUNTDOWN = intPreferencesKey("countdown_s")
        val SENSITIVITY = stringPreferencesKey("sensitivity")
        val SOUND = booleanPreferencesKey("sound_detection")
        val AUTO_START = booleanPreferencesKey("auto_start")
        val TRIP_WATCHER = booleanPreferencesKey("trip_watcher")
        val ROUNDS = intPreferencesKey("call_rounds")
        val FINAL_CALL = booleanPreferencesKey("final_call")
        val CAR_BT_ADDRESS = stringPreferencesKey("car_bt_address")
        val CAR_BT_NAME = stringPreferencesKey("car_bt_name")
    }
}
