package com.nuvio.tv.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.nuvio.tv.R

@Immutable
data class VoiceSearchState(
    val isAvailable: Boolean,
    val isListening: Boolean,
    val rmsLevel: Float,
    val launch: () -> Unit
)

@Composable
fun rememberVoiceSearch(
    onQueryRecognized: (String) -> Unit
): VoiceSearchState {
    val context = LocalContext.current
    val strVoiceNoSpeechState = rememberUpdatedState(stringResource(R.string.search_voice_no_speech))
    val strVoiceMicPermissionState = rememberUpdatedState(stringResource(R.string.search_voice_mic_permission))
    val strVoiceFailedState = rememberUpdatedState(stringResource(R.string.search_voice_failed))
    val strVoiceUnavailable = stringResource(R.string.search_voice_unavailable)

    var isVoiceListening by remember { mutableStateOf(false) }
    var voiceRmsLevel by remember { mutableFloatStateOf(0f) }
    val onVoiceQueryResultState = rememberUpdatedState<(String) -> Unit> { recognized ->
        if (recognized.isNotBlank()) {
            onQueryRecognized(recognized)
        } else {
            Toast.makeText(context, strVoiceNoSpeechState.value, Toast.LENGTH_SHORT).show()
        }
    }

    val isVoiceSearchAvailable = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    val recognizerHolder = remember(context, isVoiceSearchAvailable) {
        object {
            var instance: SpeechRecognizer? = null
        }
    }
    val recognitionListener = remember(recognizerHolder, context) {
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                voiceRmsLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                isVoiceListening = false
                voiceRmsLevel = 0f
                Log.w("VoiceSearch", "Voice recognition error: $error")
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        Toast.makeText(context, strVoiceNoSpeechState.value, Toast.LENGTH_SHORT).show()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> Unit
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        Toast.makeText(context, strVoiceMicPermissionState.value, Toast.LENGTH_SHORT).show()
                    else ->
                        Toast.makeText(context, strVoiceFailedState.value, Toast.LENGTH_SHORT).show()
                }
            }

            override fun onResults(resultsBundle: Bundle?) {
                isVoiceListening = false
                voiceRmsLevel = 0f
                val recognized = resultsBundle
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .replace("\u200E", "")
                    .replace("\u200F", "")
                    .trim()
                onVoiceQueryResultState.value(recognized)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
        }
    }
    val buildRecognizeIntent: () -> Intent = {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
    }
    val startVoiceListening: () -> Unit = {
        val recognizer = recognizerHolder.instance
            ?: if (isVoiceSearchAvailable) {
                runCatching {
                    SpeechRecognizer.createSpeechRecognizer(context).apply {
                        setRecognitionListener(recognitionListener)
                    }
                }.getOrNull()?.also { recognizerHolder.instance = it }
            } else {
                null
            }
        if (recognizer == null) {
            isVoiceListening = false
            Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
        } else {
            isVoiceListening = true
            runCatching {
                recognizer.cancel()
                recognizer.startListening(buildRecognizeIntent())
            }.onFailure {
                isVoiceListening = false
                Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }
    var recordAudioPermissionGranted by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val requestAudioPermission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        recordAudioPermissionGranted = granted
        if (granted) {
            startVoiceListening()
        } else {
            Toast.makeText(context, strVoiceMicPermissionState.value, Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(recognizerHolder) {
        onDispose {
            recognizerHolder.instance?.setRecognitionListener(null)
            recognizerHolder.instance?.destroy()
            recognizerHolder.instance = null
        }
    }

    val launchVoiceSearch: () -> Unit = {
        if (!isVoiceSearchAvailable) {
            Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
        } else if (!recordAudioPermissionGranted) {
            requestAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            startVoiceListening()
        }
    }

    return remember(
        isVoiceSearchAvailable,
        isVoiceListening,
        voiceRmsLevel,
        recognizerHolder,
        recordAudioPermissionGranted
    ) {
        VoiceSearchState(
            isAvailable = isVoiceSearchAvailable,
            isListening = isVoiceListening,
            rmsLevel = voiceRmsLevel,
            launch = launchVoiceSearch
        )
    }
}
