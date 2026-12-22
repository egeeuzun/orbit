package com.orbit.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.browser.R
import com.orbit.browser.databinding.DialogShieldBinding

/**
 * Brave Browser tarzı Kalkan &amp; Koruma alt sayfası.
 */
class ShieldSheet(
    private val context: Context,
    private val host: String,
    private val blockedOnPage: Int,
    private val blockedTotal: Long,
    private val isProtectionActive: Boolean,
    private val onShowRequests: () -> Unit,
    private val onToggleProtection: (active: Boolean) -> Unit,
    /** Genel engelleme düzeyi ([Prefs.BLOCK_STANDARD] / [Prefs.BLOCK_STRICT]). */
    private val blockingLevel: Int = com.orbit.browser.data.Prefs.BLOCK_STRICT,
    private val onLevelChanged: ((Int) -> Unit)? = null,
    /** Sitenin ikonu; varsa başlıkta kalkanın yerine gösterilir. */
    private val favicon: android.graphics.Bitmap? = null
) {

    fun show() {
        val dialog = BottomSheetDialog(context)
        val binding = DialogShieldBinding.inflate(LayoutInflater.from(context))
        // İçerik küçük ekranda (540x960) ekrana sığmıyor; kaydırılabilir olmalı.
        dialog.setContentView(androidx.core.widget.NestedScrollView(context).apply {
            isFillViewport = true
            addView(binding.root)
        })

        binding.shieldHost.text = host
        binding.shieldBlockedPageCount.text = blockedOnPage.toString()
        binding.shieldBlockedTotalCount.text = String.format("%,d", blockedTotal)

        fun applyState(active: Boolean) {
            binding.shieldSwitch.isChecked = active
            if (active) {
                binding.shieldStatusBadge.setText(R.string.shield_protection_active)
                binding.shieldStatusBadge.setTextColor(Color.parseColor("#16A34A")) // Green
                binding.shieldToggleSub.setText(R.string.shield_toggle_sub_active)
                binding.shieldIcon.setImageResource(R.drawable.ic_shield)
                binding.shieldIcon.imageTintList = ColorStateList.valueOf(
                    com.google.android.material.color.MaterialColors.getColor(
                        binding.root, androidx.appcompat.R.attr.colorPrimary))
            } else {
                binding.shieldStatusBadge.setText(R.string.shield_protection_disabled)
                binding.shieldStatusBadge.setTextColor(Color.parseColor("#EA580C")) // Orange
                binding.shieldToggleSub.setText(R.string.shield_toggle_sub_disabled)
                binding.shieldIcon.setImageResource(R.drawable.ic_shield_off)
                binding.shieldIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#EA580C")) // Orange
            }
        }

        applyState(isProtectionActive)

        // Site ikonu varsa kalkanın yerine yalnızca o gösterilir.
        if (favicon != null) {
            binding.shieldFavicon.setImageBitmap(favicon)
            binding.shieldFavicon.visibility = android.view.View.VISIBLE
            binding.shieldIcon.visibility = android.view.View.GONE
        }

        // Engelleme düzeyi: tüm siteler için geçerli (Ayarlar'daki ile aynı).
        val standard = com.orbit.browser.data.Prefs.BLOCK_STANDARD
        fun levelSub(level: Int) = binding.shieldLevelSub.setText(
            if (level == standard) R.string.block_level_standard_sum else R.string.block_level_strict_sum
        )
        binding.shieldLevelGroup.check(
            if (blockingLevel == standard) R.id.shieldLevelStandard else R.id.shieldLevelStrict
        )
        levelSub(blockingLevel)
        binding.shieldLevelCard.alpha = if (isProtectionActive) 1f else 0.5f
        for (i in 0 until binding.shieldLevelGroup.childCount) {
            binding.shieldLevelGroup.getChildAt(i).isEnabled = isProtectionActive && onLevelChanged != null
        }
        binding.shieldLevelGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val level = if (id == R.id.shieldLevelStandard) standard else com.orbit.browser.data.Prefs.BLOCK_STRICT
            levelSub(level)
            // Koruma anahtarı gibi: pencere kapanır, sayfa yeni düzeyle yenilenir.
            binding.root.postDelayed({
                dialog.dismiss()
                onLevelChanged?.invoke(level)
            }, 150)
        }

        binding.shieldSwitch.setOnCheckedChangeListener { _, isChecked ->
            applyState(isChecked)
            dialog.dismiss()
            onToggleProtection(isChecked)
        }

        binding.shieldRequestsButton.setOnClickListener {
            dialog.dismiss()
            onShowRequests()
        }

        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
