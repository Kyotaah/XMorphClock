package com.drdisagree.xmorphclock.xposed.adapter

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import com.drdisagree.xmorphclock.xposed.clock.ClockHost
import com.drdisagree.xmorphclock.xposed.hook.HookEnv
import com.drdisagree.xmorphclock.xposed.hook.findMethod
import com.drdisagree.xmorphclock.xposed.hook.hookAfter
import com.drdisagree.xmorphclock.xposed.hook.isVisibleOnScreen
import com.drdisagree.xmorphclock.xposed.hook.onEachPreDrawGate
import com.drdisagree.xmorphclock.xposed.prefs.ModulePrefs
import com.drdisagree.xmorphclock.xposed.report.HookReporter
import java.lang.ref.WeakReference
import java.lang.reflect.Method

/**
 * Transsion (Infinix / Tecno / itel, XOS / HiOS) lockscreen.
 *
 * These ROMs replace AOSP's ClockSection with TrClockSection. It never adds a clock face from a
 * ClockController: it only constrains an existing view with id lockscreen_clock_view, which
 * TrKeyguardClockViewBinder builds with Transsion's own KeyguardClockInteractor and
 * (re)adds to the keyguard root asynchronously (findViewById, removeView, addView).
 *
 * So the stock-AOSP hooks in ClockSectionAdapter never fire. Here we watch the root passed to
 * TrClockSection.addViews and swap whatever view carries the clock id for our slot every time
 * it is re-added.
 */
class TranssionClockAdapter : ClockAdapter {

    override val name = "TranssionClock"

    private val sectionClass: Class<*>? by lazy { HookEnv.findClass(SECTION_CLASS) }

    private val addViews: Method? by lazy {
        sectionClass?.findMethod(ADD_VIEWS) { method ->
            method.parameterCount == 1 && ViewGroup::class.java.isAssignableFrom(method.parameterTypes[0])
        }
    }

    private val removeViews: Method? by lazy {
        sectionClass?.findMethod(REMOVE_VIEWS) { method ->
            method.parameterCount == 1 && ViewGroup::class.java.isAssignableFrom(method.parameterTypes[0])
        }
    }

    private val applyConstraints: Method? by lazy {
        sectionClass?.findMethod(APPLY_CONSTRAINTS) { it.parameterCount == 1 }
    }

    private val constraints: ConstraintSetAccess? by lazy {
        applyConstraints?.parameterTypes?.firstOrNull()?.let { constraintSetAccess(it) }
    }

    private val clockViewClass: Class<*>? by lazy { HookEnv.findClass(CLOCK_VIEW_CLASS) }

    private var slot: View? = null
    private var stock: WeakReference<View>? = null
    private var watchedRoot: WeakReference<ViewGroup>? = null
    private var clockId = View.NO_ID
    private var lastCancel = 0L
    private var active = false

    override fun isSupported(): Boolean =
        addViews != null && applyConstraints != null && constraints != null && clockViewClass != null

    override fun probes(): Map<String, Boolean> = linkedMapOf(
        "TrClockSection" to (sectionClass != null),
        "TrClockSection.addViews" to (addViews != null),
        "TrClockSection.removeViews" to (removeViews != null),
        "TrClockSection.applyConstraints" to (applyConstraints != null),
        "KeyguardClockView" to (clockViewClass != null),
        "ConstraintSet" to (constraints != null)
    )

    override fun install(host: ClockHost) {
        HookEnv.log("$TAG install: addViews=${addViews != null} removeViews=${removeViews != null} applyConstraints=${applyConstraints != null} enabled=${host.isEnabled}")
        addViews?.hookAfter { chain, _ ->
            HookReporter.count("trAddViews")
            val root = chain.args.getOrNull(0) as? ViewGroup ?: return@hookAfter
            HookEnv.log("$TAG addViews: root=${root.javaClass.name} children=${describe(root)}")
            watch(host, root)
        }
        removeViews?.hookAfter { _, _ ->
            HookEnv.log("$TAG removeViews")
            detach()
        }
        applyConstraints?.hookAfter { chain, _ ->
            HookReporter.count("trApplyConstraints")
            val set = chain.args.getOrNull(0) ?: return@hookAfter
            HookEnv.log("$TAG applyConstraints: enabled=${host.isEnabled} slotId=${slot?.id} clockId=$clockId")
            if (!host.isEnabled) {
                restore()
                return@hookAfter
            }
            constrain(set)
        }
    }

    private var lastDump = 0L
    private var lastWindows = 0L

    private fun chain(view: View?): String {
        val out = StringBuilder()
        var current: Any? = view
        var steps = 0
        while (current is View && steps < 14) {
            out.append(current.javaClass.simpleName).append(":v").append(current.visibility)
                .append(":a").append(current.alpha).append(" < ")
            current = current.parent
            steps++
        }
        return out.toString()
    }

    /** Every top-level window SystemUI owns, with any clock-like views inside it. */
    private fun dumpWindows() {
        try {
            val global = Class.forName("android.view.WindowManagerGlobal")
            val instance = global.getMethod("getInstance").invoke(null)
            val field = global.getDeclaredField("mViews").apply { isAccessible = true }
            val views = field.get(instance) as? List<*> ?: return
            views.forEachIndexed { index, item ->
                val view = item as? View ?: return@forEachIndexed
                val params = view.layoutParams as? WindowManager.LayoutParams
                val found = mutableListOf<String>()
                scan(view, found, 0)
                HookEnv.log(
                    "$TAG window#$index ${view.javaClass.simpleName} title=${params?.title} type=${params?.type} " +
                        "vis=${view.visibility} shown=${view.isShown} a=${view.alpha} ${view.width}x${view.height} " +
                        "clocks=${found.size}: ${found.take(5).joinToString(" | ")}"
                )
            }
        } catch (throwable: Throwable) {
            HookEnv.log("$TAG windows failed", throwable)
        }
    }

    /** Finds every clock-looking view in the whole window, wherever Transsion put it. */
    private fun scan(view: View, out: MutableList<String>, depth: Int) {
        if (out.size >= 12 || depth > 40) return
        val cls = view.javaClass.name
        if (cls.contains("Clock") || cls.contains("TimeTextView")) {
            val entry = try {
                if (view.id != View.NO_ID) view.resources.getResourceEntryName(view.id) else "-"
            } catch (_: Throwable) {
                "?"
            }
            val parent = view.parent
            out += "$entry:${view.javaClass.simpleName} parent=${parent?.javaClass?.simpleName}" +
                "(${(parent as? View)?.let { p -> try { if (p.id != View.NO_ID) p.resources.getResourceEntryName(p.id) else "-" } catch (_: Throwable) { "?" } }}) " +
                "vis=${view.visibility} shown=${view.isShown} a=${view.alpha} ${view.width}x${view.height}"
            if (cls.contains("ClockSlot")) return
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) scan(view.getChildAt(index), out, depth + 1)
        }
    }

    private fun describe(root: ViewGroup): String = (0 until root.childCount).joinToString(", ") { index ->
        val child = root.getChildAt(index)
        val entry = try {
            if (child.id != View.NO_ID) root.resources.getResourceEntryName(child.id) else "-"
        } catch (_: Throwable) {
            "?"
        }
        "$entry:${child.javaClass.simpleName}:vis=${child.visibility}"
    }

    @SuppressLint("DiscouragedApi")
    private fun watch(host: ClockHost, root: ViewGroup) {
        val id = root.resources.getIdentifier(CLOCK_ID, ID_TYPE, root.context.packageName)
        if (id == 0) {
            HookEnv.log("TranssionClock: $CLOCK_ID not found")
            return
        }
        clockId = id
        HookEnv.log("$TAG watch: clockId=$id alreadyWatching=${watchedRoot?.get() === root}")
        if (watchedRoot?.get() === root) return
        watchedRoot = WeakReference(root)
        root.onEachPreDrawGate {
            if (!host.isEnabled) {
                restore()
                return@onEachPreDrawGate true
            }
            if (!root.isVisibleOnScreen()) return@onEachPreDrawGate true
            val changed = enforce(host, root)
            val nowDump = SystemClock.uptimeMillis()
            if (!changed && nowDump - lastDump > DUMP_MS) {
                lastDump = nowDump
                HookEnv.log("$TAG frame: slotAttached=${slot?.parent != null} slotVis=${slot?.visibility} slotShown=${slot?.isShown} stock=${stock?.get() != null}")
                val found = mutableListOf<String>()
                scan(root.rootView, found, 0)
                HookEnv.log("$TAG clockViews(${found.size}): ${found.joinToString(" | ")}")
                HookEnv.log("$TAG slotChain: ${chain(slot)}")
                if (nowDump - lastWindows > WINDOWS_MS) {
                    lastWindows = nowDump
                    dumpWindows()
                }
            }
            mirrorVisibility()
            val now = SystemClock.uptimeMillis()
            if (changed && now - lastCancel > CANCEL_GAP_MS) {
                lastCancel = now
                false
            } else {
                true
            }
        }
    }

    private fun enforce(host: ClockHost, root: ViewGroup): Boolean {
        var changed = false
        for (position in root.childCount - 1 downTo 0) {
            val child = root.getChildAt(position)
            if (child.id != clockId || child === slot) continue
            val ours = slotFor(host, root)
            val params = child.layoutParams
            root.removeView(child)
            (ours.parent as? ViewGroup)?.removeView(ours)
            ours.id = clockId
            ours.visibility = child.visibility
            val at = position.coerceIn(0, root.childCount)
            if (params != null) root.addView(ours, at, params) else root.addView(ours, at)
            stock = WeakReference(child)
            HookEnv.log("$TAG swap: replaced ${child.javaClass.name} at $position with ${ours.javaClass.name} id=$clockId vis=${child.visibility}")
            changed = true
        }
        if (changed) {
            HookReporter.count("trSwap")
            if (!active) {
                active = true
                HookReporter.adapter(name)
            }
        }
        return changed
    }

    /** Transsion keeps toggling visibility on its own (now detached) clock view; follow it. */
    private fun mirrorVisibility() {
        val ours = slot ?: return
        val original = stock?.get() ?: return
        if (ours.parent != null && ours.visibility != original.visibility) {
            ours.visibility = original.visibility
        }
    }

    private fun slotFor(host: ClockHost, root: ViewGroup): View {
        val existing = slot
        if (existing != null && existing.context === root.context) return existing
        return host.createSlot(root.context, large = true, pinned = true, capWidth = true).also { slot = it }
    }

    private fun constrain(set: Any) {
        val access = constraints ?: return
        val id = slot?.id?.takeIf { it != View.NO_ID } ?: clockId.takeIf { it != View.NO_ID } ?: return
        try {
            HookEnv.log("$TAG constrain: id=$id dynamic=${ModulePrefs.isDynamicClock}")
            access.wrapHeight(set, id)
            if (ModulePrefs.isDynamicClock) access.fillWidth(set, id) else access.spanParent(set, id)
        } catch (throwable: Throwable) {
            HookEnv.log("Clock constraints failed", throwable)
        }
    }

    private fun restore() {
        HookEnv.log("$TAG restore")
        val ours = slot ?: return
        val parent = ours.parent as? ViewGroup ?: return
        val original = stock?.get()
        val position = parent.indexOfChild(ours)
        val params = ours.layoutParams
        parent.removeView(ours)
        if (original != null && original.parent == null) {
            if (params != null) parent.addView(original, position.coerceIn(0, parent.childCount), params)
            else parent.addView(original, position.coerceIn(0, parent.childCount))
        }
    }

    private fun detach() {
        (slot?.parent as? ViewGroup)?.removeView(slot)
        watchedRoot = null
    }
}

private const val TAG = "TranssionClock"
private const val DUMP_MS = 2_000L
private const val WINDOWS_MS = 6_000L
private const val SECTION_CLASS = "com.android.systemui.keyguard.ui.sections.TrClockSection"
private const val CLOCK_VIEW_CLASS = "com.transsion.keyguard.clock.ui.KeyguardClockView"
private const val ADD_VIEWS = "addViews"
private const val REMOVE_VIEWS = "removeViews"
private const val APPLY_CONSTRAINTS = "applyConstraints"
private const val CLOCK_ID = "lockscreen_clock_view"
private const val ID_TYPE = "id"
private const val CANCEL_GAP_MS = 500L
