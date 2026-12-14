package com.drdisagree.xmorphclock.engine.render

import android.os.Build
import android.text.TextDirectionHeuristics
import java.util.EnumSet

internal object TextScripts {

    private const val FIRST_JOINING = 0x0600

    private val JOINING = EnumSet.of(
        Character.UnicodeScript.ARABIC,
        Character.UnicodeScript.SYRIAC,
        Character.UnicodeScript.NKO,
        Character.UnicodeScript.MANDAIC,
        Character.UnicodeScript.MONGOLIAN
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            addAll(
                listOf(
                    Character.UnicodeScript.ADLAM,
                    Character.UnicodeScript.HANIFI_ROHINGYA,
                    Character.UnicodeScript.SOGDIAN,
                    Character.UnicodeScript.PSALTER_PAHLAVI,
                    Character.UnicodeScript.MANICHAEAN
                )
            )
        }
    }

    fun isRtl(text: CharSequence): Boolean =
        text.isNotEmpty() && TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)

    fun tracking(text: CharSequence, tracking: Float): Float =
        if (tracking != 0f && isJoining(text)) 0f else tracking

    private fun isJoining(text: CharSequence): Boolean {
        var index = 0
        while (index < text.length) {
            val point = Character.codePointAt(text, index)
            if (point >= FIRST_JOINING && Character.UnicodeScript.of(point) in JOINING) return true
            index += Character.charCount(point)
        }
        return false
    }
}
