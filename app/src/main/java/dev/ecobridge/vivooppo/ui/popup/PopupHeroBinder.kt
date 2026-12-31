package dev.ecobridge.vivooppo.ui.popup

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.ecobridge.vivooppo.ui.AgslTurntableView
import dev.ecobridge.vivooppo.ui.PopupHeroMediaStore
import dev.ecobridge.vivooppo.ui.SlotMediaView

/**
 * Single binding & fallback coordinator for the popup hero stage (FULL vs dual EARBUDS/CASE).
 * Eliminates duplicated side-slot binding code between initial load and model error fallback.
 */
internal class PopupHeroBinder(
    private val context: Context,
    private val fullMediaView: SlotMediaView,
    private val dualRow: LinearLayout,
    private val rightSlotHolder: View,
    private val earbudsMediaView: SlotMediaView,
    private val caseMediaView: SlotMediaView,
    private val earbudsTurntable: AgslTurntableView,
    private val caseTurntable: AgslTurntableView,
) {
    data class Result(
        val useEarbudsTurntable: Boolean,
        val useCaseTurntable: Boolean,
        val customCardBgColor: Int?,
        val animateEarbudsFloat: Boolean = false,
    )

    fun bind(darkMode: Boolean, budsOnly: Boolean = false): Result {
        fullMediaView.release()
        earbudsMediaView.release()
        caseMediaView.release()

        if (budsOnly) {
            return bindEarbudsOnly()
        }

        rightSlotHolder.visibility = View.VISIBLE
        val full = PopupHeroMediaStore.load(context, PopupHeroMediaStore.Slot.FULL)
        if (full != null) {
            dualRow.visibility = View.GONE
            fullMediaView.visibility = View.VISIBLE
            val customBg = (full as? PopupHeroMediaStore.LoadedMedia.Video)
                ?.config?.preferredSegment()?.resolveBackgroundColorArgb(darkMode)
            fullMediaView.bind(full)
            return Result(
                useEarbudsTurntable = false,
                useCaseTurntable = false,
                customCardBgColor = customBg,
                animateEarbudsFloat = false,
            )
        }
        return bindDualSlots(allowModel = true)
    }

    fun fallbackFromFullModel(): Result = bindDualSlots(allowModel = false)

    fun fallbackEarbudsToTurntable() {
        earbudsMediaView.visibility = View.GONE
        earbudsTurntable.visibility = View.VISIBLE
    }

    fun fallbackCaseToTurntable() {
        caseMediaView.visibility = View.GONE
        caseTurntable.visibility = View.VISIBLE
    }

    private fun bindEarbudsOnly(): Result {
        fullMediaView.visibility = View.GONE
        dualRow.visibility = View.VISIBLE
        // Hiding the case slot lets the single left slot center across the full hero width.
        rightSlotHolder.visibility = View.GONE
        caseMediaView.visibility = View.GONE
        caseTurntable.visibility = View.GONE

        val media = PopupHeroMediaStore.loadEarbudsOnly(context)
        return if (media != null) {
            earbudsTurntable.visibility = View.GONE
            earbudsMediaView.visibility = View.VISIBLE
            earbudsMediaView.bind(media)
            Result(
                useEarbudsTurntable = false,
                useCaseTurntable = false,
                customCardBgColor = null,
                animateEarbudsFloat = media is PopupHeroMediaStore.LoadedMedia.Image,
            )
        } else {
            earbudsMediaView.visibility = View.GONE
            earbudsTurntable.visibility = View.VISIBLE
            Result(
                useEarbudsTurntable = true,
                useCaseTurntable = false,
                customCardBgColor = null,
                animateEarbudsFloat = false,
            )
        }
    }

    private fun bindDualSlots(allowModel: Boolean): Result {
        fullMediaView.visibility = View.GONE
        dualRow.visibility = View.VISIBLE
        rightSlotHolder.visibility = View.VISIBLE
        val useEarbuds = bindSideSlot(
            slot = PopupHeroMediaStore.Slot.EARBUDS,
            mediaView = earbudsMediaView,
            turntable = earbudsTurntable,
            allowModel = allowModel,
        )
        val useCase = bindSideSlot(
            slot = PopupHeroMediaStore.Slot.CASE,
            mediaView = caseMediaView,
            turntable = caseTurntable,
            allowModel = allowModel,
        )
        return Result(
            useEarbudsTurntable = useEarbuds,
            useCaseTurntable = useCase,
            customCardBgColor = null,
            animateEarbudsFloat = false,
        )
    }

    private fun bindSideSlot(
        slot: PopupHeroMediaStore.Slot,
        mediaView: SlotMediaView,
        turntable: AgslTurntableView,
        allowModel: Boolean,
    ): Boolean {
        val media = PopupHeroMediaStore.load(context, slot)
        val usable = media != null && (allowModel || media !is PopupHeroMediaStore.LoadedMedia.Model)
        return if (usable) {
            turntable.visibility = View.GONE
            mediaView.visibility = View.VISIBLE
            mediaView.bind(media!!)
            false
        } else {
            mediaView.visibility = View.GONE
            turntable.visibility = View.VISIBLE
            true
        }
    }
}
