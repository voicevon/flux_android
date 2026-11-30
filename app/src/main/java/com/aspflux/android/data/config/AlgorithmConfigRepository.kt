package com.aspflux.android.data.config

import android.content.Context
import android.net.Uri
import com.aspflux.android.domain.model.AlgorithmConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

class AlgorithmConfigRepository(private val context: Context) {

    private val configFile: File
        get() = File(context.filesDir, "algorithm_config.json")

    private val _config = MutableStateFlow(loadFromDisk())
    val config: StateFlow<AlgorithmConfig> = _config.asStateFlow()

    private fun loadFromDisk(): AlgorithmConfig {
        return runCatching {
            if (configFile.exists()) {
                AlgorithmConfig.fromJson(configFile.readText())
            } else {
                AlgorithmConfig()
            }
        }.getOrElse { AlgorithmConfig() }
    }

    fun updateLive(transform: (AlgorithmConfig) -> AlgorithmConfig) {
        _config.value = transform(_config.value)
    }

    suspend fun saveCurrent(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            configFile.writeText(_config.value.toJson())
        }
    }

    suspend fun resetToDefaults(): AlgorithmConfig = withContext(Dispatchers.IO) {
        val defaults = AlgorithmConfig()
        _config.value = defaults
        runCatching { configFile.writeText(defaults.toJson()) }
        defaults
    }

    suspend fun exportToUri(uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                stream.write(_config.value.toJson().toByteArray(Charsets.UTF_8))
            } ?: error("无法打开导出文件流")
        }
    }

    suspend fun importFromUri(uri: Uri): Result<AlgorithmConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
                stream.bufferedReader(Charsets.UTF_8).readText()
            } ?: error("无法读取配置文件")
            val parsed = AlgorithmConfig.fromJson(raw)
            _config.value = parsed
            configFile.writeText(parsed.toJson())
            parsed
        }
    }
}
