package com.notifsense.core

import android.content.Context
import android.util.Log
import org.pytorch.IValue
import org.pytorch.LiteModuleLoader
import org.pytorch.Module
import org.pytorch.Tensor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class PytorchInference(
    context: Context,
    modelAssetName: String = DEFAULT_MODEL_ASSET
) {
    private val module: Module = LiteModuleLoader.load(assetFilePath(context, modelAssetName))

    fun run(features: FloatArray): FloatArray {
        require(features.size == FEATURE_SIZE) {
            "Expected $FEATURE_SIZE features, got ${features.size}"
        }

        val inputTensor = Tensor.fromBlob(features, longArrayOf(1, FEATURE_SIZE.toLong()))
        val outputTensor = module.forward(IValue.from(inputTensor)).toTensor()
        val output = outputTensor.dataAsFloatArray
        require(output.size == OUTPUT_LABELS) {
            "Expected $OUTPUT_LABELS output labels, got ${output.size}"
        }
        return output
    }

    private fun assetFilePath(context: Context, assetName: String): String {
        val outFile = File(context.filesDir, assetName)
        if (outFile.exists() && outFile.length() > 0) {
            return outFile.absolutePath
        }

        try {
            context.assets.open(assetName).use { inputStream ->
                FileOutputStream(outFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                    outputStream.flush()
                }
            }
        } catch (e: IOException) {
            throw IllegalStateException("Failed to load asset model: $assetName", e)
        }

        Log.i(TAG, "Loaded model asset: $assetName")
        return outFile.absolutePath
    }

    companion object {
        private const val TAG = "PytorchInference"
        private const val DEFAULT_MODEL_ASSET = "notifsense_android.ptl"
        const val FEATURE_SIZE = 79
        const val OUTPUT_LABELS = 9
    }
}
