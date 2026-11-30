package com.aspflux.android.data.sample

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.aspflux.android.domain.model.AlgorithmConfig
import com.aspflux.android.domain.model.CameraIntrinsics
import com.aspflux.android.domain.model.PipelineResult
import com.aspflux.android.domain.model.SampleExportMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SampleCaptureRepository(private val context: Context) {

    fun getCalibrationRootDir(): File {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: context.filesDir
        return File(baseDir, "FluxAsparagus/calibration").apply {
            if (!exists()) mkdirs()
        }
    }

    fun getFixedIntrinsicsFile(): File = File(getCalibrationRootDir(), "camera_intrinsics.json")

    fun createCalibrationPhotoSessionDir(): File {
        val timestampStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date(System.currentTimeMillis()))
        return File(getCalibrationRootDir(), "photos_$timestampStr").apply {
            if (!exists()) mkdirs()
        }
    }

    fun buildCalibrationPhotoFile(
        sessionDir: File,
        sampleNumber: Int,
        poseIndex: Int
    ): File {
        if (!sessionDir.exists()) sessionDir.mkdirs()
        val fileName = "calib_%02d_pose%02d.jpg".format(sampleNumber, poseIndex + 1)
        return File(sessionDir, fileName)
    }

    suspend fun saveCalibrationPhoto(
        outFile: File,
        bitmap: Bitmap
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            FileOutputStream(outFile).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    error("标定原图 JPEG 写入失败")
                }
            }
            outFile
        }
    }

    suspend fun saveIntrinsicsJsonToFixedPath(intrinsics: CameraIntrinsics): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val outFile = getFixedIntrinsicsFile()
                outFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                outFile.writeText(intrinsics.toJson(), Charsets.UTF_8)
                outFile
            }
        }

    suspend fun loadIntrinsicsJsonFromFixedPath(): Result<CameraIntrinsics> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = getFixedIntrinsicsFile()
                if (!file.exists()) {
                    error("固定路径下未找到内参文件: ${file.absolutePath}")
                }
                CameraIntrinsics.fromJson(file.readText(Charsets.UTF_8))
            }
        }

    suspend fun clearAllCalibrationArtifacts(): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val fixedJson = getFixedIntrinsicsFile()
                if (fixedJson.exists() && !fixedJson.delete()) {
                    error("无法删除固定内参文件: ${fixedJson.absolutePath}")
                }
                val rootDir = getCalibrationRootDir()
                val photoDirs = rootDir.listFiles { file ->
                    file.isDirectory && file.name.startsWith("photos_")
                }.orEmpty()
                photoDirs.forEach { dir ->
                    if (!dir.deleteRecursively()) {
                        error("无法删除标定原图目录: ${dir.name}")
                    }
                }
            }
        }

    suspend fun saveSample(
        originalBitmap: Bitmap,
        result: PipelineResult,
        config: AlgorithmConfig
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val timestampStr = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(Date(result.timestampMs))
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                ?: context.filesDir
            val sampleDir = File(baseDir, "FluxAsparagus/samples/$timestampStr")
            if (!sampleDir.exists()) sampleDir.mkdirs()

            val imageName = "original_$timestampStr.png"
            val imageFile = File(sampleDir, imageName)
            FileOutputStream(imageFile).use { out ->
                originalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            val metadata = SampleExportMetadata(
                timestampMs = result.timestampMs,
                imageFileName = imageName,
                calibration = result.calibration,
                spears = result.spears,
                timings = result.timings,
                config = config
            )
            val jsonFile = File(sampleDir, "metadata_$timestampStr.json")
            jsonFile.writeText(AlgorithmConfig.jsonFormat.encodeToString(metadata))

            sampleDir
        }
    }

    suspend fun saveRawPhotoToGallery(bitmap: Bitmap): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val timestampStr = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(Date(System.currentTimeMillis()))
            val displayName = "flux_raw_$timestampStr.png"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/FluxAsparagus"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建相册图片条目")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            error("PNG 编码写入失败")
                        }
                    } ?: error("无法打开相册输出流")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    resolver.delete(uri, null, null)
                    throw t
                }
                displayName
            } else {
                val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                    ?: context.filesDir
                val dir = File(baseDir, "FluxAsparagus")
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, displayName)
                FileOutputStream(outFile).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        error("PNG 编码写入失败")
                    }
                }
                outFile.name
            }
        }
    }
}
