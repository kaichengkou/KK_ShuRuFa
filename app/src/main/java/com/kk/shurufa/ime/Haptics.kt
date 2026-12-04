package com.kk.shurufa.ime

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.Fn
import java.util.concurrent.ConcurrentHashMap

/**
 * Every moment the keyboard can vibrate for; each one has its own effect, strength and length, and
 * [system]: the phone's own feedback for that kind of moment, for 系统.
 */
enum class HapticEvent(val id: String, val title: String, val defType: String, val defAmp: Int, val defMs: Int, val system: Int = HapticFeedbackConstants.KEYBOARD_TAP) {
    // The keys use the phone's own tuned click (a haptic primitive) at a strength [defAmp]/255:
    // crisp where a short buzz is soft and dull, and never a full-strength jolt on motors without
    // amplitude control. Backspace a little firmer than letters, a held one a light tick per step.
    LETTER("letter", "字母和字符键", "prim_click", 140, 14),
    FUNCTION("function", "功能键", "prim_click", 155, 16),
    SPACE("space", "空格", "prim_click", 140, 16),
    BACKSPACE("backspace", "删除", "prim_click", 180, 18),
    REPEAT("repeat", "长按连续删除（每删一个字）", "prim_tick", 100, 7),
    ENTER("enter", "回车", "click", 90, 20),
    POPUP("popup", "长按弹出选项", "prim_click", 215, 24, HapticFeedbackConstants.LONG_PRESS),
    OPTION("option", "在选项间滑动", "tick", 40, 8, HapticFeedbackConstants.CLOCK_TICK),
    CURSOR("cursor", "拖动光标", "tick", 35, 6,
        if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.TEXT_HANDLE_MOVE else HapticFeedbackConstants.CLOCK_TICK),
    GESTURE("gesture", "手势生效（切换语言、清空、撤销）", "double", 120, 20,
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS);

    companion object {
        /** 系统 is the phone's own keyboard feedback (what fcitx5 and HeliBoard give when no length is set). */
        val TYPES = listOf("off" to "关", "system" to "系统", "prim_click" to "清脆", "prim_tick" to "轻点", "tick" to "轻触", "click" to "点击", "heavy" to "重击", "double" to "双击", "custom" to "自定义")
    }
}

/**
 * Vibration and key sounds. Both are binder calls that can take milliseconds on some phones, so
 * they run on a thread of their own and a slide that ticks on every step never waits for them.
 * 系统 is played on [anchor], a view on screen, as the phone's own keyboard does it.
 */
class Haptics(context: Context, private val prefs: Prefs, private val anchor: () -> View? = { null }) {
    private val vib: Vibrator = if (Build.VERSION.SDK_INT >= 31)
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    else @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun type(e: HapticEvent) = prefs.sp.getString("hap_${e.id}_type", e.defType) ?: e.defType
    fun amp(e: HapticEvent) = prefs.sp.getInt("hap_${e.id}_amp", e.defAmp)
    fun ms(e: HapticEvent) = prefs.sp.getInt("hap_${e.id}_ms", e.defMs)

    // at the display's priority: a buzz that lands late, behind a dictionary loading, no longer
    // feels like the key, and the work it does is a few binder calls
    private val thread = HandlerThread("kk-feedback", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val worker = Handler(thread.looper)
    private val effects = ConcurrentHashMap<HapticEvent, Any>()
    private val none = Any()
    private val touch: android.os.VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= 33) android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH) else null

    /** Settings changed: build the effects again on next use. */
    fun invalidate() = effects.clear()

    fun play(e: HapticEvent) {
        if (!prefs.vibrate) return
        if (type(e) == "system") { system(e); return }
        worker.post {
            val effect = effects.getOrPut(e) { build(e) ?: none }
            if (effect is VibrationEffect) runCatching {
                // as touch feedback: the system's 触摸振动 setting and strength apply to it
                if (Build.VERSION.SDK_INT >= 33) vib.vibrate(effect, touch!!) else vib.vibrate(effect)
            }
        }
    }

    /**
     * The phone's own feedback, tuned by its maker for its motor and following its settings (the
     * keyboard vibration switch of Android 14+ among them); asked of a view, so on this thread.
     */
    private fun system(e: HapticEvent) {
        anchor()?.performHapticFeedback(e.system, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }

    /** The key sound for a key with function [fn] (null for characters), when 按键音 is on. */
    fun click(fn: Fn?) {
        if (!prefs.sound) return
        val fx = when (fn) {
            Fn.BACKSPACE -> AudioManager.FX_KEYPRESS_DELETE
            Fn.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
            Fn.ENTER -> AudioManager.FX_KEYPRESS_RETURN
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }
        val vol = prefs.soundVolume
        worker.post { audio.playSoundEffect(fx, vol) }
    }

    /** The keyboard is going away: its thread with it. */
    fun release() = thread.quitSafely()

    private fun build(e: HapticEvent): VibrationEffect? = when (type(e)) {
        "off", "system" -> null
        "custom" -> custom(e)
        "prim_click", "prim_tick" -> primitive(e, if (type(e) == "prim_tick") 2 else 1)
        else -> if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(
            when (type(e)) {
                "tick" -> VibrationEffect.EFFECT_TICK
                "heavy" -> VibrationEffect.EFFECT_HEAVY_CLICK
                "double" -> VibrationEffect.EFFECT_DOUBLE_CLICK
                else -> VibrationEffect.EFFECT_CLICK
            }
        ) else custom(e)
    }

    /**
     * A haptic primitive (Android 11+, where the phone supports it) at the event's strength;
     * otherwise the predefined tick or click, and on old phones the custom pulse.
     */
    private fun primitive(e: HapticEvent, kind: Int): VibrationEffect {
        val prim = if (kind == 2) VibrationEffect.Composition.PRIMITIVE_TICK else VibrationEffect.Composition.PRIMITIVE_CLICK
        if (Build.VERSION.SDK_INT >= 30 && vib.areAllPrimitivesSupported(prim)) {
            return VibrationEffect.startComposition().addPrimitive(prim, (amp(e) / 255f).coerceIn(0.05f, 1f)).compose()
        }
        if (Build.VERSION.SDK_INT >= 29) return VibrationEffect.createPredefined(if (kind == 2) VibrationEffect.EFFECT_TICK else VibrationEffect.EFFECT_CLICK)
        return custom(e)
    }

    private fun custom(e: HapticEvent): VibrationEffect =
        if (vib.hasAmplitudeControl()) VibrationEffect.createOneShot(ms(e).toLong(), amp(e).coerceIn(1, 255))
        else VibrationEffect.createOneShot(ms(e).toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
}
