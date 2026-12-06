package ru.morseflash.light

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import ru.morseflash.light.core.MorseCodec
import ru.morseflash.light.databinding.ActivityMainBinding
import ru.morseflash.light.rx.LuminanceAnalyzer
import ru.morseflash.light.rx.MorseReceiverEngine
import ru.morseflash.light.tx.FlashlightService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Экран приложения: две независимые части — передатчик (вспышка) и приёмник (камера).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding

    // --- приёмник ---
    private var cameraProvider: ProcessCameraProvider? = null
    private var receiverEngine: MorseReceiverEngine? = null
    private var analyzer: LuminanceAnalyzer? = null
    private var analysisExecutor: ExecutorService? = null
    private var receiving = false
    private var lastLevelUiMs = 0L

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startReceiving() else toast(getString(R.string.permission_camera))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        setupTransmitter()
        setupReceiver()
        requestNotificationPermission()
    }

    /** Android 13+: без разрешения не покажется уведомление foreground-сервиса. */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onDestroy() {
        stopReceiving()
        super.onDestroy()
    }

    // ================= ПЕРЕДАТЧИК =================

    private fun setupTransmitter() {
        val speedLabel = { unit: Long -> getString(R.string.tx_speed, unit) }
        b.txSpeed.text = speedLabel(unitMs())

        b.speedSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                b.txSpeed.text = speedLabel(unitMs())
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        b.inputText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b2: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b2: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) = showPreview(s?.toString().orEmpty())
        })
        showPreview(b.inputText.text?.toString().orEmpty())

        b.btnSend.setOnClickListener { send() }
        b.btnStop.setOnClickListener { stopSending() }
    }

    /**
     * Живой предпросмотр: морзе-код + предупреждение о символах, которых нет
     * в таблице (эмодзи, №, редкие знаки). Без подсказки русское слово может
     * «молча» исчезнуть из предпросмотра, и пользователь не поймёт почему.
     */
    private fun showPreview(text: String) {
        b.morsePreview.text = MorseCodec.textToMorse(text)
        val skipped = MorseCodec.unsupported(text)
        b.txWarn.text = getString(R.string.tx_unsupported, skipped)
        b.txWarn.visibility = if (skipped.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Точка в миллисекундах: SeekBar progress 0..340 -> 60..400 мс. */
    private fun unitMs(): Long = (b.speedSeek.progress + 60).toLong()

    private fun send() {
        val text = b.inputText.text?.toString().orEmpty().trim()
        if (text.isEmpty()) {
            toast(getString(R.string.tx_empty))
            return
        }
        // Фонарик и камера не работают одновременно — сначала глушим приёмник
        if (receiving) stopReceiving()

        FlashlightService.start(this, text, unitMs())
        setSendingUi(true)
        b.txStatus.text = getString(R.string.tx_running)
    }

    private fun stopSending() {
        FlashlightService.stop(this)
        setSendingUi(false)
        b.txStatus.text = getString(R.string.tx_idle)
    }

    private fun setSendingUi(sending: Boolean) {
        b.btnSend.isEnabled = !sending
        b.btnStop.isEnabled = sending
    }

    // ================= ПРИЁМНИК =================

    private fun setupReceiver() {
        b.rxAlphabet.addOnButtonCheckedListener { _, checkedId, _ ->
            receiverEngine?.alphabet = alphabetFor(checkedId)
        }
        b.btnRx.setOnClickListener {
            if (receiving) stopReceiving() else startReceivingRequest()
        }
        b.btnClear.setOnClickListener {
            receiverEngine?.reset()
            b.receivedText.text = ""
            b.receivedMorse.text = ""
        }
        b.sensSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                receiverEngine?.sensitivity = (progress + 5) / 100f
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
    }

    private fun startReceivingRequest() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startReceiving()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startReceiving() {
        if (receiving) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            toast(getString(R.string.permission_camera))
            return
        }

        val engine = MorseReceiverEngine(
            unitMs = 200L,
            sensitivity = (b.sensSeek.progress + 5) / 100f,
            alphabet = alphabetFor(b.rxAlphabet.checkedButtonId)
        ).apply {
            listener = object : MorseReceiverEngine.Listener {
                override fun onMorseChanged(morse: String, text: String) = runOnUiThread {
                    b.receivedMorse.text = morse
                    b.receivedText.text = text
                    if (text.isNotBlank()) {
                        b.rxStatus.text = getString(R.string.rx_received_count, text.length)
                    }
                }

                override fun onStatus(status: String) = runOnUiThread {
                    b.rxStatus.text = status
                }
            }
        }
        receiverEngine = engine

        val exec = Executors.newSingleThreadExecutor()
        analysisExecutor = exec
        val analyzer = LuminanceAnalyzer(engine) { level ->
            val now = System.currentTimeMillis()
            if (now - lastLevelUiMs > 120) {
                lastLevelUiMs = now
                runOnUiThread { b.levelLabel.text = getString(R.string.rx_level, level.toInt()) }
            }
        }
        this.analyzer = analyzer

        val preview = Preview.Builder().build().apply {
            setSurfaceProvider(b.previewView.surfaceProvider)
        }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
            .apply { setAnalyzer(exec, analyzer) }

        lifecycleScope.launch {
            try {
                val provider = getCameraProvider()
                cameraProvider = provider
                provider.unbindAll()
                provider.bindToLifecycle(
                    this@MainActivity,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )

                receiving = true
                setRxUi(true)
                b.rxStatus.text = getString(R.string.rx_receiving)
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось запустить камеру", e)
                toast(getString(R.string.tx_camera_error, e.message.orEmpty()))
                stopReceiving()
            }
        }
    }

    private fun stopReceiving() {
        receiving = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        analyzer = null
        analysisExecutor?.shutdown()
        analysisExecutor = null
        receiverEngine = null
        setRxUi(false)
    }

    /** Асинхронно получает ProcessCameraProvider (нельзя вызывать .get() из main-потока). */
    private suspend fun getCameraProvider(): ProcessCameraProvider =
        suspendCancellableCoroutine { cont ->
            val future = ProcessCameraProvider.getInstance(this)
            future.addListener({
                try {
                    cont.resume(future.get())
                } catch (e: Throwable) {
                    cont.resumeWithException(e)
                }
            }, ContextCompat.getMainExecutor(this))
        }

    private fun setRxUi(running: Boolean) {
        b.btnRx.text = getString(
            if (running) R.string.btn_rx_stop else R.string.btn_rx_start
        )
        if (!running) b.rxStatus.text = getString(R.string.rx_idle)
        b.levelLabel.text = getString(R.string.rx_level, 0)
    }

    /** Кнопка переключателя -> таблица разбора. */
    private fun alphabetFor(buttonId: Int): MorseCodec.DecodeMode = when (buttonId) {
        R.id.btnAlphaRu -> MorseCodec.DecodeMode.RU
        R.id.btnAlphaEn -> MorseCodec.DecodeMode.EN
        else -> MorseCodec.DecodeMode.AUTO
    }

    // ================= СЛУЖЕБНОЕ =================

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        const val TAG = "MainActivity"
    }
}
