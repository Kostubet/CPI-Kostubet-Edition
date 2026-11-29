package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceControl
import android.view.View
import com.cosmod.launcherglass.util.AppGenieTrajectory
import com.cosmod.launcherglass.util.Ba31kGenieMotion
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.min

/** Shapes the app surface on the native ColorOS transition timeline. */
internal object AppGenieTransition {
    private var attempted = false
    private var installed = false
    private data class Frame(
        val native: Matrix, val crop: Rect, val screen: RectF, val nativeScreen: RectF,
        val leash: SurfaceControl, val transaction: Any,
        val record: Any?, val openFraction: Double, val iconLeft: Double,
        val iconWidth: Double, val row: Double,
        val opening: Boolean, val time: Long,
        val droplet: Float, val swipe: Boolean,
        val config: Ba31kAppTransitions.Config,
        var radiusTarget: Any? = null, var replayMatrix: FloatArray? = null
    )
    private val warped = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<SurfaceControl, Boolean>()))
    private val frame = ThreadLocal<Frame>()
    private val pendingSource = ThreadLocal<RectF>()
    private val sources = Collections.synchronizedMap(WeakHashMap<Any, RectF>())
    private val paths = Collections.synchronizedMap(WeakHashMap<Any, AppGenieTrajectory>())
    private val widgetTransition = ThreadLocal<Boolean>()
    private val ba31kIconBounds = ThreadLocal<RectF>()
    private val widgetHelpers = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Any, Boolean>()))
    private val animationDirection = ThreadLocal<Boolean>()
    private val scratch = ThreadLocal.withInitial { FloatArray(16) }
    private val identity = FloatArray(16).apply {
        this[0] = 1f
        this[5] = 1f
        this[10] = 1f
        this[15] = 1f
    }
    private var speedInstalled = false
    private var cornersInstalled = false
    private var launcherContract = "unresolved"
    private var legacyCompatible = false
    private var layers: GenieTransitionLayers? = null
    private val openingTypes = setOf("LAUNCH_FROM_HOME", "PRE_START3_LAUNCH",
        "LAUNCH_FROM_RECENTS", "SWIPE_BREAK_LAUNCH")
    private val closingTypes = setOf("REMOTE_CLOSE_TO_HOME", "PREDICTIVE_BACK_TO_HOME",
        "SWIPE_TO_HOME", "SWIPE_TO_CLIENT_HOME")

    private fun active() = Ba31kAppTransitions.config != null

    fun diagnostics() = "iOS motion enabled=${active()}, installed=$installed, colorOs16=$legacyCompatible, speed=$speedInstalled, corners=$cornersInstalled, icon=" + (layers?.iconInstalled == true) + ", iconFrames=${layers?.projectedFrames() ?: 0}, replay=" + (layers?.replayInstalled == true) + ", contract=$launcherContract"

    fun usesProjectedIcon(): Boolean {
        val config = Ba31kAppTransitions.config ?: return false
        return installed && layers?.supportsIconProjection() == true && config.projectsWindow &&
            (config.opening || config.closing) && ValueAnimator.areAnimatorsEnabled()
    }

    fun install(loader: ClassLoader) {
        if (attempted) return
        attempted = true
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        try {
            val (helper,contract) = GenieLauncherContract.window(loader)
            val params = contract.params
            val target = contract.target
            val transaction = contract.surface.transaction
            val builder = contract.surface.builder
            val record = contract.record
            val transform = contract.transform
            val matrix = helper.declaredFields.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Matrix::class.java
            }.apply { isAccessible = true }
            val crop = helper.getDeclaredField("c").apply { isAccessible = true }
            check(crop.type == Rect::class.java)
            val type = helper.declaredFields.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type.isEnum
            }.apply { isAccessible = true }
            val fullBounds = helper.declaredMethods.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.parameterCount == 0 &&
                    it.returnType == Rect::class.java
            }.apply { isAccessible = true }
            val rotating = runCatching {params.getDeclaredMethod("b")}.getOrNull()
                ?: helper.declaredMethods.single {java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.contentEquals(arrayOf(params)) && it.returnType==Boolean::class.javaPrimitiveType}
            check(rotating.returnType == Boolean::class.javaPrimitiveType)
            val targetLeash = target.getDeclaredField("d").apply { isAccessible = true }
            check(targetLeash.type == SurfaceControl::class.java)
            val canTransform = helper.declaredMethods.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, target)) &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }.apply { isAccessible = true }
            val anchorHeight = params.getDeclaredField("d").apply { isAccessible = true }
            check(anchorHeight.type == Float::class.javaPrimitiveType)
            val setMatrix = contract.surface.matrix
            val setPerspective = contract.surface.perspective
            val surface = builder.declaredFields.single {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == SurfaceControl::class.java
            }.apply { isAccessible = true }
            launcherContract = "${transaction.name} -> ${builder.name}, target=${target.name}, record=${record.name}"
            val transitionLayers = GenieTransitionLayers(setPerspective, identity)
            layers = transitionLayers
            installFrameScope(loader, hooks)
            val getIconBounds = runCatching {
                loader.loadClass("com.android.launcher3.BubbleTextView")
                    .getDeclaredMethod("getIconBounds", Rect::class.java).apply { isAccessible = true }
            }.getOrNull()
            for(pipeline in GenieLauncherContract.pipelines(loader,params))hooks+=XposedBridge.hookMethod(pipeline,object:XC_MethodHook(){
                override fun beforeHookedMethod(p:MethodHookParam){transitionLayers.beginFrame()}
                override fun afterHookedMethod(p:MethodHookParam){transitionLayers.endFrame()}
            })

            val sourceMethods = setOf("startAppLaunchWindowAnim", "startAppCloseWindowAnim")
            for (name in listOf("OplusLauncherAppTransitionHelper", "OplusLauncherAppTransitionHelperV2")) {
                val owner = XposedHelpers.findClassIfExists("com.android.launcher3.anim.$name", loader) ?: continue
                for (method in owner.declaredMethods) {
                    if (method.name !in sourceMethods) continue
                    val viewIndex = method.parameterTypes.indexOfFirst { View::class.java.isAssignableFrom(it) }
                    if (viewIndex < 0) continue
                    hooks += XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(p: MethodHookParam) {
                            p.setObjectExtra("cpiPreviousWidget", widgetTransition.get())
                            p.setObjectExtra("cpiPreviousSource", pendingSource.get())
                            val view = p.args[viewIndex] as? View
                            val widget = widgetTransition.get() == true || PhotoWidgetMaterial.transitionHost(view) != null
                            widgetTransition.set(widget)
                            pendingSource.remove()
                            if (widget || !active() || view == null || !view.isAttachedToWindow ||
                                view.width <= 0 || view.height <= 0) return
                            val drawnBounds = Rect()
                            if (getIconBounds?.declaringClass?.isInstance(view) == true) {
                                runCatching { getIconBounds.invoke(view, drawnBounds) }
                            }
                            val location = IntArray(2)
                            view.getLocationOnScreen(location)
                            val rect = if (drawnBounds.isEmpty) RectF(
                                location[0].toFloat(), location[1].toFloat(),
                                location[0] + view.width.toFloat(), location[1] + view.height.toFloat(),
                            ) else RectF(drawnBounds).apply {
                                val matrix = Matrix()
                                view.transformMatrixToGlobal(matrix)
                                matrix.mapRect(this)
                                val globalOrigin = floatArrayOf(0f, 0f)
                                matrix.mapPoints(globalOrigin)
                                offset(location[0] - globalOrigin[0], location[1] - globalOrigin[1])
                            }
                            if (!rect.isEmpty) pendingSource.set(rect)
                        }

                        override fun afterHookedMethod(p: MethodHookParam) {
                            val widget = p.getObjectExtra("cpiPreviousWidget") as? Boolean
                            if (widget == null) widgetTransition.remove() else widgetTransition.set(widget)
                            val source = p.getObjectExtra("cpiPreviousSource") as? RectF
                            if (source == null) pendingSource.remove() else pendingSource.set(source)
                        }
                    })
                }
            }
            val sourceCapture = object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (widgetTransition.get() == true) widgetHelpers.add(p.thisObject)
                    pendingSource.get()?.let { sources[p.thisObject] = it }
                }
            }
            hooks += XposedBridge.hookAllConstructors(helper, sourceCapture)
            cornersInstalled = runCatching { installDroplet(builder, hooks); true }.getOrElse {
                GlassLogger.limited("AppGenieTransition", "corners") { "Droplet contract unavailable: $it" }
                false
            }

            hooks += XposedBridge.hookMethod(transform, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    p.setObjectExtra("cpiGeniePrevious", frame.get())
                    frame.remove()
                    val config = Ba31kAppTransitions.config ?: return
                    if (!PrefsHelper.enabled || !ValueAnimator.areAnimatorsEnabled()) return
                    try {
                        val widget = widgetTransition.get() == true || p.thisObject in widgetHelpers
                        val parameters = p.args[0]
                        val name = (type.get(p.thisObject) as Enum<*>).name
                        val opening = animationDirection.get() ?: when (name) {
                            in openingTypes -> true
                            in closingTypes -> false
                            else -> return
                        }
                        if (widget || name == "LAUNCH_FROM_RECENTS") return
                        if (!(if (opening) config.opening else config.closing)) return
                        if ((if(java.lang.reflect.Modifier.isStatic(rotating.modifiers))rotating.invoke(null,parameters) else rotating.invoke(parameters)) == true) return
                        val appTargets = p.args[1] as Array<*>
                        val mode = p.args[2] as Int
                        val preferred = p.args[8]?.takeIf { candidate -> appTargets.any { it === candidate } }
                        val selected = preferred?.takeIf { canTransform.invoke(p.thisObject, mode, it) == true }
                            ?: appTargets.singleOrNull {
                                it != null && canTransform.invoke(p.thisObject, mode, it) == true
                            }
                            ?: return
                        val primary = targetLeash.get(selected) as? SurfaceControl ?: return
                        if (!primary.isValid) return
                        val bounds = fullBounds.invoke(p.thisObject) as Rect
                        val native = p.args[5] as RectF
                        if (bounds.isEmpty || native.isEmpty || bounds.width() >= bounds.height()) return
                        val anchor = (anchorHeight.getFloat(parameters) / bounds.height())
                            .takeIf { it in 0.015f..(if (widget) .65f else .30f) } ?: .065f
                        val ratio = native.height() / bounds.height()
                        if (!ratio.isFinite()) return
                        val captured = ba31kIconBounds.get() ?: pendingSource.get()
                        val icon = captured?.takeIf { isIconBounds(it, bounds) }
                            ?: sources[p.thisObject]?.takeIf { isIconBounds(it, bounds) }
                            ?: native.takeIf { ratio < .17f && isIconBounds(it, bounds) }?.let(::RectF)
                        if (icon != null) sources[p.thisObject] = icon
                        val iconHeight = icon?.let { it.height() / bounds.height() } ?: anchor
                        val progress = ((ratio - iconHeight) / (1f - iconHeight)).coerceIn(0f, 1f)
                        val remaining = (1f - ratio).coerceAtLeast(.2f)
                        val fromX = 2f * ((icon?.centerX() ?: native.centerX()) - bounds.exactCenterX()) /
                            (bounds.width() * if (icon == null) remaining else 1f)
                        val fromY = 2f * ((icon?.centerY() ?: native.centerY()) - bounds.exactCenterY()) /
                            (bounds.height() * if (icon == null) remaining else 1f)
                        if (!fromX.isFinite() || !fromY.isFinite()) return
                        val iconWidth = (icon?.width() ?: anchor * bounds.height()) / bounds.width()
                        val swipe = name == "SWIPE_TO_HOME" || name == "SWIPE_TO_CLIENT_HOME"
                        val time=System.nanoTime()
                        if (config.backdrop) {
                            Ba31kTransitionBackdrop.publish(progress.toDouble(),opening,time)
                        }
                        val droplet = Ba31kGenieMotion.droplet(progress.toDouble(), opening, config.droplet)
                        val adjusted = if (config.trajectory && icon != null) {
                            val path = synchronized(paths) { paths.getOrPut(p.thisObject, ::AppGenieTrajectory) }
                            fitFrame(path, native, icon, bounds, opening)
                        } else null
                        if (!config.projectsWindow && droplet == 0f && adjusted == null) return
                        if (adjusted != null) {
                            p.args[5] = adjusted
                            GlassLogger.limited("AppGenieTransition", "trajectory", 2000) {
                                "Reference trajectory active, opening=$opening"
                            }
                        }
                        frame.set(Frame(matrix.get(p.thisObject) as Matrix, crop.get(p.thisObject) as Rect,
                            adjusted ?: RectF(native), RectF(native), primary, p.args[3], p.args[4],
                            progress.toDouble(), (fromX + 1.0 - iconWidth) * .5,
                            iconWidth.toDouble(), fromY.toDouble(), opening, time, droplet, swipe, config))
                    } catch (error: Throwable) {
                        GlassLogger.limited("AppGenieTransition", "frame") { "Native transition retained: $error" }
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    val previous = p.getObjectExtra("cpiGeniePrevious") as? Frame
                    if (previous == null) frame.remove() else frame.set(previous)
                }
            })
            hooks += XposedBridge.hookMethod(setMatrix, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val current = frame.get()?.takeIf { p.args[0] === it.native }
                    if (current == null && warped.isEmpty() && !transitionLayers.hasIconWork()) return
                    try {
                        val leash = surface.get(p.thisObject) as? SurfaceControl ?: return
                        if (!leash.isValid) return
                        if (transitionLayers.captureIcon(p.thisObject, leash, p.args[0] as Matrix)) return
                        transitionLayers.clearIcon(p.thisObject, leash)
                        if (current == null || current.leash != leash || current.crop.isEmpty) {
                            if (warped.remove(leash)) setPerspective.invoke(p.thisObject, identity)
                            return
                        }
                        current.radiusTarget = p.thisObject
                        // The record survives changes to the underlying app surface on fast reversals.
                        val owner = current.record ?: leash
                        val pose = Ba31kAppTransitions.deformation(owner, current.config, current.openFraction,
                            current.iconLeft, current.iconWidth, current.row, current.opening, current.swipe, current.time)
                        val bounds = current.crop
                        val out = scratch.get()!!
                        val left = bounds.left.toFloat()
                        val top = bounds.top.toFloat()
                        val width = bounds.width().toFloat()
                        val height = bounds.height().toFloat()
                        val perspective = pose?.let { deformation ->
                            out.also { deformation.writeMatrix(it,left,top,width,height) }.takeIf { it.all(Float::isFinite) }
                        }
                        if (perspective == null) {
                            if (warped.remove(leash)) {
                                setPerspective.invoke(p.thisObject, identity)
                                current.replayMatrix = identity
                            }
                        } else {
                            setPerspective.invoke(p.thisObject, perspective)
                            warped.add(leash)
                            if (current.record != null && transitionLayers.replayInstalled) {
                                current.replayMatrix = perspective.copyOf()
                            }
                        }
                        val weight = (1 - Ba31kGenieMotion.ease((current.openFraction - .24) / .26)).toFloat()
                        val overlap = if (pose != null && perspective != null && weight > 0f && usesProjectedIcon()) {
                            val iconPerspective = FloatArray(16).also {
                                pose.scaled(weight).writeMatrix(it, left, top, width, height)
                            }
                            val appMatrix = FloatArray(9).also(current.native::getValues)
                            GenieTransitionLayers.SharedProjection(iconPerspective, appMatrix, pose, weight)
                        } else null

                        transitionLayers.stageWindow(current.transaction, current.screen,
                            current.nativeScreen, current.openFraction, current.time, overlap)
                        if (perspective != null) Ba31kAppTransitions.recordFrame(current.opening)
                    } catch (error: Throwable) {
                        GlassLogger.limited("AppGenieTransition", "matrix") { "Native matrix retained: $error" }
                    }
                }
            })
            transitionLayers.installIcon(loader, params, contract.surface, hooks,
                active = {
                    val config = Ba31kAppTransitions.config
                    PrefsHelper.enabled && config != null && (usesProjectedIcon() || config.trajectory) &&
                        ValueAnimator.areAnimatorsEnabled() && widgetTransition.get() != true
                })
            transitionLayers.installReplay(loader, record, hooks, active = { PrefsHelper.enabled && active() }) { owner ->
                frame.get()?.takeIf { it.record === owner }?.let { current ->
                    current.replayMatrix?.let { GenieTransitionLayers.Replay(it, current.time) }
                }
            }
            speedInstalled = installSpeed(loader, type.type, hooks, sourceCapture)
            installed = true
            GlassLogger.i("AppGenieTransition", "ColorOS genie transition hooks installed: $launcherContract")
        } catch (error: Throwable) {
            hooks.forEach { it.unhook() }
            installed = false
            speedInstalled = false
            cornersInstalled = false
            layers = null
            if (android.os.Build.VERSION.SDK_INT == 36) legacyCompatible = Ba31kColorOs16.install(loader)
            if (!legacyCompatible) GlassLogger.e("AppGenieTransition", "Window transform contract unavailable", error)
        }
    }

    private fun installFrameScope(loader: ClassLoader, hooks: MutableList<XC_MethodHook.Unhook>) {
        for (owner in GenieLauncherContract.callbacks(loader)) {
            val opening=owner.name.contains("startAppLaunchWindowAnim")
            if(!opening && !owner.name.contains("startAppCloseWindowAnim"))continue
            val widget = owner.declaredFields.singleOrNull {
                it.name == "\$isWidget" && it.type == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            val iconRect = owner.declaredFields.firstOrNull {
                it.name in setOf("\$iconRect","\$iconRectF") && it.type == RectF::class.java
            }?.apply { isAccessible = true }
            val capturedRects = if (iconRect == null) owner.declaredFields.filter {
                !Modifier.isStatic(it.modifiers) && (it.type == RectF::class.java || it.type == Rect::class.java)
            }.onEach { it.isAccessible = true } else emptyList()
            if (widget == null && iconRect == null && capturedRects.isEmpty()) continue
            val update = owner.declaredMethods.singleOrNull {
                val args = it.parameterTypes
                it.name == "onUpdate" && it.returnType == Void.TYPE && args.size == 6 &&
                    args[0] == RectF::class.java && args.drop(1).all { type -> type == Float::class.javaPrimitiveType }
            } ?: continue
            hooks += XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (active()) {
                        layers?.beginFrame()
                        p.setObjectExtra("cpiGenieFrameScope", true)
                    }
                    p.setObjectExtra("cpiPreviousWidget", widgetTransition.get())
                    p.setObjectExtra("cpiPreviousDirection", animationDirection.get())
                    val isWidget = widgetTransition.get() == true || widget?.getBoolean(p.thisObject) == true
                    widgetTransition.set(isWidget)
                    animationDirection.set(opening)
                    val config = Ba31kAppTransitions.config
                    if (config != null) {
                        p.setObjectExtra("cpiBa31kIconScope",true)
                        p.setObjectExtra("cpiBa31kPreviousIcon",ba31kIconBounds.get())
                        val current = p.args[0] as? RectF
                        val icon = (iconRect?.get(p.thisObject) as? RectF)?.takeUnless { it.isEmpty }
                            ?: if (current == null) null else capturedRects.mapNotNull { field ->
                                when (val value = field.get(p.thisObject)) {
                                    is RectF -> value
                                    is Rect -> RectF(value)
                                    else -> null
                                }
                            }.filter {
                                val aspect = it.width() / it.height()
                                val margin = current.width() * .65f
                                !it.isEmpty && aspect in .65f..1.5f && it !== current &&
                                    it.width() <= current.width() * 1.08f && it.height() <= current.height() * 1.08f &&
                                    it.centerX() in (current.left - margin)..(current.right + margin) &&
                                    it.centerY() in (current.top - margin)..(current.bottom + margin)
                            }.minByOrNull { it.width() * it.height() }
                        if (icon == null) ba31kIconBounds.remove() else ba31kIconBounds.set(icon)
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.getObjectExtra("cpiGenieFrameScope") == true) layers?.endFrame()
                    widgetTransition.set(p.getObjectExtra("cpiPreviousWidget") as? Boolean)
                    animationDirection.set(p.getObjectExtra("cpiPreviousDirection") as? Boolean)
                    if (p.getObjectExtra("cpiBa31kIconScope") == true) {
                        val previous = p.getObjectExtra("cpiBa31kPreviousIcon") as? RectF
                        if (previous == null) ba31kIconBounds.remove() else ba31kIconBounds.set(previous)
                    }
                }
            })
        }
    }

    private fun isIconBounds(icon: RectF, full: Rect): Boolean =
        icon.width() / full.width() in .015f.. .50f &&
            icon.height() / full.height() in .01f.. .30f &&
            icon.width() / icon.height() in .55f..1.65f &&
            icon.centerX() in full.left.toFloat()..full.right.toFloat() &&
            icon.centerY() in full.top.toFloat()..full.bottom.toFloat()

    private fun fitFrame(path: AppGenieTrajectory, native: RectF, icon: RectF, full: Rect,
                         opening: Boolean): RectF? {
        fun normalize(rect: RectF) = AppGenieTrajectory.Frame(
            (rect.centerX() - full.left) / full.width(),
            (rect.centerY() - full.top) / full.height(),
            rect.width() / full.width(), rect.height() / full.height(),
        )
        val fitted = path.fit(normalize(native), normalize(icon), opening) ?: return null
        val x = full.left + fitted.x * full.width()
        val y = full.top + fitted.y * full.height()
        val halfWidth = fitted.width * full.width() / 2f
        val halfHeight = native.height() / 2f
        return RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
    }

    private fun installDroplet(builder: Class<*>, hooks: MutableList<XC_MethodHook.Unhook>) {
        val float = Float::class.javaPrimitiveType
        val methods = builder.declaredMethods.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        val rounded = methods.single {
            it.parameterTypes.contentEquals(arrayOf(float, float, Int::class.javaPrimitiveType)) &&
                (it.returnType == builder || it.returnType == Void.TYPE)
        }
        val radius = methods.singleOrNull {
            it.name == "d" && it.parameterTypes.contentEquals(arrayOf(float)) &&
                (it.returnType == builder || it.returnType == Void.TYPE)
        }
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val current = frame.get() ?: return
                if (current.radiusTarget !== p.thisObject || current.droplet <= 0f || current.crop.isEmpty) return
                current.radiusTarget = null
                val native = p.args[0] as Float
                val limit = min(current.crop.width(), current.crop.height()) * .5f
                if (native.isFinite() && native >= 0f && native < limit) {
                    p.args[0] = native + (limit - native) * current.droplet
                }
            }
        }
        hooks += XposedBridge.hookMethod(rounded, hook)
        if (radius != null) hooks += XposedBridge.hookMethod(radius, hook)
    }

    private fun installSpeed(loader: ClassLoader, animationType: Class<*>,
                             hooks: MutableList<XC_MethodHook.Unhook>, sourceCapture: XC_MethodHook): Boolean {
        // 17.3.12 sets up all channels through this setter before starting the shared spring.
        val spring = XposedHelpers.findClassIfExists("com.android.quickstep.util.animation.CustomRectFSpringAnim", loader)
            ?: return false
        val channel = XposedHelpers.findClassIfExists(spring.name + "\$SpringChannel", loader) ?: return false
        val kind = spring.declaredFields.singleOrNull { it.type == animationType }
            ?.apply { isAccessible = true } ?: return false
        val float = Float::class.javaPrimitiveType
        val setter = spring.declaredMethods.singleOrNull {
            it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(channel, float, float))
        } ?: return false
        hooks += XposedBridge.hookAllConstructors(spring, sourceCapture)
        hooks += XposedBridge.hookMethod(setter, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val config = Ba31kAppTransitions.config ?: return
                if (!PrefsHelper.enabled || !ValueAnimator.areAnimatorsEnabled() ||
                    widgetTransition.get() == true || p.thisObject in widgetHelpers) return
                val name = (kind.get(p.thisObject) as? Enum<*>)?.name ?: return
                if (name == "LAUNCH_FROM_RECENTS") return
                val swipe = name == "SWIPE_TO_HOME" || name == "SWIPE_TO_CLIENT_HOME"
                if (name in openingTypes && config.opening)
                    Ba31kAppTransitions.tuneSpring(p.args,config,opening=true,swipe=false)
                else if (name in closingTypes && config.closing)
                    Ba31kAppTransitions.tuneSpring(p.args,config,opening=false,swipe=swipe)
            }
        })
        return true
    }
}
