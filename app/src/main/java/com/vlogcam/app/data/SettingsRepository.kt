package com.vlogcam.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "vlogcam_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val resolution = stringPreferencesKey("resolution")
        val frameRate = stringPreferencesKey("frame_rate")
        val hdrVideo = booleanPreferencesKey("hdr_video")
        val bitrate = stringPreferencesKey("bitrate")
        val stabilization = stringPreferencesKey("stabilization")
        val ois = booleanPreferencesKey("ois")
        val recordAudio = booleanPreferencesKey("record_audio")
        val photoFormat = stringPreferencesKey("photo_format")
        val photoResolution = stringPreferencesKey("photo_resolution")
        val processing = stringPreferencesKey("processing")
        val grid = booleanPreferencesKey("grid")
        val mirror = booleanPreferencesKey("mirror_front")
        val level = booleanPreferencesKey("level")
    }

    val settings: Flow<VlogSettings> = context.dataStore.data.map { p ->
        val d = VlogSettings()
        VlogSettings(
            resolution = p.enum(Keys.resolution, d.resolution),
            frameRate = p.enum(Keys.frameRate, d.frameRate),
            hdrVideo = p[Keys.hdrVideo] ?: d.hdrVideo,
            bitrate = p.enum(Keys.bitrate, d.bitrate),
            stabilization = p.enum(Keys.stabilization, d.stabilization),
            opticalStabilization = p[Keys.ois] ?: d.opticalStabilization,
            recordAudio = p[Keys.recordAudio] ?: d.recordAudio,
            photoFormat = p.enum(Keys.photoFormat, d.photoFormat),
            photoResolution = p.enum(Keys.photoResolution, d.photoResolution),
            processing = p.enum(Keys.processing, d.processing),
            showGrid = p[Keys.grid] ?: d.showGrid,
            mirrorFrontCamera = p[Keys.mirror] ?: d.mirrorFrontCamera,
            showLevel = p[Keys.level] ?: d.showLevel,
        )
    }

    suspend fun save(s: VlogSettings) {
        context.dataStore.edit { p ->
            p[Keys.resolution] = s.resolution.name
            p[Keys.frameRate] = s.frameRate.name
            p[Keys.hdrVideo] = s.hdrVideo
            p[Keys.bitrate] = s.bitrate.name
            p[Keys.stabilization] = s.stabilization.name
            p[Keys.ois] = s.opticalStabilization
            p[Keys.recordAudio] = s.recordAudio
            p[Keys.photoFormat] = s.photoFormat.name
            p[Keys.photoResolution] = s.photoResolution.name
            p[Keys.processing] = s.processing.name
            p[Keys.grid] = s.showGrid
            p[Keys.mirror] = s.mirrorFrontCamera
            p[Keys.level] = s.showLevel
        }
    }

    private inline fun <reified E : Enum<E>> Preferences.enum(key: Preferences.Key<String>, default: E): E =
        this[key]?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
}
