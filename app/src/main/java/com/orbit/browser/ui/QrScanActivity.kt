package com.orbit.browser.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.journeyapps.barcodescanner.ViewfinderView
import com.orbit.browser.R

/**
 * QR kod tarayıcı. Çözümleme tamamen cihazda (ZXing); görüntü hiçbir yere
 * gönderilmez. Kamera izni yoksa ya da kamera yoksa görselden taranabilir.
 *
 * Bulunan metin [EXTRA_TEXT] ile geri döner; ne yapılacağına (aç, ara,
 * kopyala) tarayıcı karar verir ve önce kullanıcıya gösterir.
 */
class QrScanActivity : AppCompatActivity() {

    private lateinit var barcode: BarcodeView
    private lateinit var hint: TextView
    private lateinit var torch: ImageButton
    private var torchOn = false
    private var done = false

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else showNoCamera(R.string.qr_no_camera_permission)
    }

    private val imagePicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) decodeImage(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        barcode = BarcodeView(this).apply {
            // Yalnızca QR: diğer biçimleri denemek her karede boşa iş.
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
        }
        root.addView(barcode, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(ViewfinderView(this, null).apply { setCameraPreview(barcode) },
            FrameLayout.LayoutParams(MATCH, MATCH))

        // Üst sıra: kapat, fener.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(iconButton(R.drawable.ic_close, R.string.qr_close) { finish() })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        torch = iconButton(R.drawable.ic_flashlight, R.string.qr_torch) { toggleTorch() }
        torch.visibility = View.GONE
        top.addView(torch)
        root.addView(top, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        // Alt kısım: yönerge ve "görselden tara".
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), 0, dp(24), dp(24))
        }
        hint = TextView(this).apply {
            setText(R.string.qr_hint)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        bottom.addView(hint)
        bottom.addView(com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.qr_from_image)
            setIconResource(R.drawable.ic_image)
            setOnClickListener { imagePicker.launch("image/*") }
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(16) })
        root.addView(bottom, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            top.setPadding(dp(4) + bars.left, dp(4) + bars.top, dp(4) + bars.right, 0)
            (bottom.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = bars.bottom
            bottom.requestLayout()
            insets
        }

        if (!hasCamera(this)) {
            showNoCamera(R.string.qr_no_camera)
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private var cameraStarted = false

    private fun startCamera() {
        cameraStarted = true
        torch.visibility = if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) View.VISIBLE else View.GONE
        barcode.decodeContinuous(BarcodeCallback { result ->
            val text = result?.text
            if (!text.isNullOrEmpty()) deliver(text)
        })
        barcode.addStateListener(object : com.journeyapps.barcodescanner.CameraPreview.StateListener {
            override fun previewSized() {}
            override fun previewStarted() {}
            override fun previewStopped() {}
            override fun cameraError(error: Exception?) { showNoCamera(R.string.qr_camera_error) }
            override fun cameraClosed() {}
        })
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) barcode.resume()
    }

    private fun showNoCamera(message: Int) {
        cameraStarted = false
        barcode.pause()
        hint.setText(message)
        torch.visibility = View.GONE
    }

    private fun toggleTorch() {
        torchOn = !torchOn
        barcode.setTorch(torchOn)
        torch.alpha = if (torchOn) 1f else 0.7f
    }

    override fun onResume() {
        super.onResume()
        if (cameraStarted && !done) barcode.resume()
    }

    override fun onPause() {
        super.onPause()
        barcode.pause()
    }

    private fun deliver(text: String) {
        if (done) return
        done = true
        barcode.pause()
        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
        finish()
    }

    /** Seçilen görselde QR arar (arka planda; büyük görseller küçültülür). */
    private fun decodeImage(uri: Uri) {
        hint.setText(R.string.qr_decoding)
        Thread {
            val text = try {
                loadScaled(uri)?.let(::decodeBitmap)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (text != null) {
                    deliver(text)
                } else {
                    hint.setText(if (cameraStarted) R.string.qr_hint else R.string.qr_no_camera_permission)
                    Toast.makeText(this, R.string.qr_not_found, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun loadScaled(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > MAX_IMAGE_SIDE || bounds.outHeight / sample > MAX_IMAGE_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun iconButton(icon: Int, label: Int, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        setColorFilter(Color.WHITE)
        contentDescription = getString(label)
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        setBackgroundResource(tv.resourceId)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_TEXT = "qr_text"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val MAX_IMAGE_SIDE = 1600

        fun hasCamera(context: Context): Boolean =
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

        /** Görseldeki QR metni; yoksa null. Önce yerel, sonra genel eşikleme denenir. */
        fun decodeBitmap(bitmap: Bitmap): String? {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            val hints = mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
            val reader = MultiFormatReader().apply { setHints(hints) }
            for (binarizer in listOf(HybridBinarizer(source), GlobalHistogramBinarizer(source),
                HybridBinarizer(source.invert()))) {
                try {
                    return reader.decodeWithState(BinaryBitmap(binarizer)).text
                } catch (_: NotFoundException) {
                } catch (_: Exception) {
                } finally {
                    reader.reset()
                }
            }
            return null
        }
    }
}
