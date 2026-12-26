// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package com.ciallo.hyperbackground.signal

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.util.LinkedHashMap
import java.util.WeakHashMap
import kotlin.math.roundToInt

private data class MobileSubscription(
    val dataSim: Boolean?,
    val dataConnected: Boolean?,
    val isDefault: Boolean?,
)

private class MobilePresentation(
    val root: ViewGroup,
    var signal: ImageView,
    var subscriptionId: Int,
) {
    var attachListenerInstalled = false
    var refreshPending = false
    var independentType: TextView? = null
    var mobileSignalContainer: ViewGroup? = null
    var mobileGroup: ViewGroup? = null
    var networkTypeView: TextView? = null
    var networkTypeSource: Any? = null
    var signalColorSource: Any? = null
    var nativeTextColor: Int? = null
    var savedIndependentView: TextView? = null
    var savedIndependentTypeface: Typeface? = null
    var hasSavedIndependentTypeface = false
    var savedIndependentTranslationY: Float? = null
    var savedIndependentMargins: IntArray? = null
    var savedIndependentParent: ViewGroup? = null
    var savedIndependentIndex: Int = -1
    var savedIndependentLayoutParams: ViewGroup.LayoutParams? = null
}

internal class SignalHooks(private val module: XposedModule) {
    private val systemUiPackageName = "com.android.systemui"
    private val mobileNetworkTypeModeKey = KEY_MOBILE_NETWORK_TYPE_MODE
    private val logTag = "HyperBGSignal"
    private fun log(priority: Int, tag: String, message: String, error: Throwable? = null) {
        if (error == null) Log.println(priority, tag, message) else Log.println(priority, tag, "$message: ${error.javaClass.simpleName}: ${error.message}")
    }
    private fun hookDeoptimized(member: Executable): HookBuilder {
        runCatching { module.deoptimize(member) }
        return module.hook(member)
    }
    private fun readInstanceField(instance: Any, name: String): Any? = readInheritedField(instance, name)
    private fun readInheritedField(target: Any?, name: String): Any? {
        var type: Class<*>? = target?.javaClass
        while (type != null) {
            val current = type
            val result = runCatching { current.getDeclaredField(name).apply { isAccessible = true }.get(target) }
            if (result.isSuccess) return result.getOrNull()
            type = current.superclass
        }
        return null
    }
    fun installVisibility(preferences: SharedPreferences) {
        val targets = java.util.concurrent.ConcurrentHashMap<Int, String>()
        module.hook(View::class.java.getMethod("setVisibility", Int::class.javaPrimitiveType))
            .setExceptionMode(ExceptionMode.PROTECTIVE).setId("hyperbg:signal-visibility")
            .intercept { chain ->
                val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                if (chain.getArg(0) == View.GONE) return@intercept chain.proceed()
                val id = view.id
                if (id <= 0) return@intercept chain.proceed()
                val name = targets[id] ?: run {
                    val key = runCatching { view.resources.getResourceName(id) }.getOrNull()
                    val short = key?.substringAfterLast('/').orEmpty()
                    val match = when (short) {
                        "mobile_signal", "mobile_signal_container", "mobile_type", "mobile_type_single", "mobile_special_5G" -> short
                        else -> ""
                    }
                    if (targets.size < 512 && key != null) targets.putIfAbsent(id, match)
                    match
                }
                if (name.isEmpty()) return@intercept chain.proceed()
                val mode = preferences.getInt(KEY_MOBILE_NETWORK_TYPE_MODE, 0).coerceIn(0, 2)
                val hideMode = preferences.getInt(KEY_MOBILE_SIGNAL_HIDE_MODE, 0).coerceIn(0, 2)
                val hide = ((name == "mobile_signal" || name == "mobile_signal_container") && shouldHideSystemMobileSignal(view, hideMode)) ||
                    ((name == "mobile_type" || name == "mobile_type_single" || name == "mobile_special_5G") && mode != 0 && !(name == "mobile_type_single" && mode == 1 && isIndependentMobileTypeView(view)))
                if (hide) chain.proceedWith(chain.thisObject, arrayOf(View.GONE)) else chain.proceed()
            }
    }
    fun installMobileSignalHook(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        mobilePreferences = preferences
        if (!mobilePreferenceListenerRegistered) {
            val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                when (key) {
                    mobileNetworkTypeModeKey,
                    KEY_MOBILE_NETWORK_TYPE_POSITION,
                    KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC,
                    KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT,
                    KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A,
                    KEY_MOBILE_NETWORK_TYPE_BOLD,
                    KEY_MOBILE_NETWORK_TYPE_SCALE,
                    KEY_MOBILE_NETWORK_TYPE_VERTICAL_OFFSET,
                    KEY_MOBILE_NETWORK_TYPE_LEFT_MARGIN,
                    KEY_MOBILE_NETWORK_TYPE_RIGHT_MARGIN,
                    -> refreshMobilePresentations()
                }
            }
            preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
            mobilePreferenceChangeListener = preferenceListener
            mobilePreferenceListenerRegistered = true
        }
        val presentationRequired = {
                preferences.getInt(KEY_MOBILE_SIGNAL_HIDE_MODE, 0).coerceIn(0, 2) == 1 ||
                preferences.getInt(mobileNetworkTypeModeKey, 0).coerceIn(0, 2) == 1
        }
        var hookCount = 0

        runCatching {
            val controllerClass = classLoader.loadClass(
                "com.android.systemui.statusbar.connectivity.MobileSignalController",
            )
            val notifyListeners = controllerClass.methods.firstOrNull { method ->
                method.name == "notifyListeners" && method.parameterCount == 1
            } ?: error("MobileSignalController.notifyListeners was not found")
            module.hook(notifyListeners)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-controller")
                .intercept { chain ->
                    val result = chain.proceed()
                    val controller = chain.thisObject ?: return@intercept result
                    updateMobileSubscription(controller)
                    refreshMobilePresentations()
                    result
                }
            hookCount++

            val updateConnectivity = controllerClass.methods.firstOrNull { method ->
                method.name == "updateConnectivity" && method.parameterCount == 2
            } ?: error("MobileSignalController.updateConnectivity was not found")
            module.hook(updateConnectivity)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-connectivity")
                .intercept { chain ->
                    val result = chain.proceed()
                    val controller = chain.thisObject ?: return@intercept result
                    updateMobileSubscription(controller)
                    refreshMobilePresentations()
                    result
                }
            hookCount++
        }.onFailure { error ->
            log( Log.WARN, logTag, "Mobile controller hook unavailable", error)
        }

        runCatching {
            val networkControllerClass = classLoader.loadClass(
                "com.android.systemui.statusbar.connectivity.NetworkControllerImpl",
            )
            val subscriptionsChanged = networkControllerClass.methods.firstOrNull { method ->
                method.name == "setCurrentSubscriptionsLocked" && method.parameterCount == 1
            } ?: error("NetworkControllerImpl.setCurrentSubscriptionsLocked was not found")
            module.hook(subscriptionsChanged)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-subscriptions")
                .intercept { chain ->
                    val result = chain.proceed()
                    updateMobileSubscriptions(chain.getArg(0) as? List<*>)
                    refreshMobilePresentations()
                    result
                }
            hookCount++
        }.onFailure { error ->
            log( Log.WARN, logTag, "Mobile subscription hook unavailable", error)
        }

        runCatching {
            val binderClass = loadFirstClass(classLoader, MOBILE_ICON_BINDER_CLASSES)
            val bindMethod = binderClass.methods.firstOrNull { method ->
                method.name == "bind" && method.parameterCount > 0 &&
                    ViewGroup::class.java.isAssignableFrom(method.parameterTypes[0])
            } ?: error("MiuiMobileIconBinder.bind was not found")
            module.hook(bindMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-bind")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.getArg(0) as? ViewGroup)?.let { root ->
                        if (presentationRequired()) {
                            registerMobilePresentation(root)
                            if (bindMethod.parameterCount > 2) captureMobileNetworkTypeSource(root, chain.getArg(2))
                            synchronized(mobileSignalLock) {
                                mobilePresentations[root]?.signalColorSource =
                                    readInheritedField(result, "\$tintLightColorFlow")
                            }
                            refreshMobilePresentations()
                        }
                    }
                    result
                }
            hookCount++
        }.onFailure { error ->
            log( Log.WARN, logTag, "Mobile binder hook unavailable", error)
        }

        runCatching {
            val interactorClass = classLoader.loadClass(
                "com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MiuiMobileIconInteractorImpl",
            )
            val typeMethods = interactorClass.methods.filter { method ->
                method.name == "getMobileTypeName" && method.parameterCount == 1
            }
            if (typeMethods.isEmpty()) error("MiuiMobileIconInteractorImpl.getMobileTypeName was not found")
            typeMethods.forEachIndexed { index, method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:mobile-network-type-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val interactor = chain.thisObject
                        val subId = readInheritedField(interactor, "subId") as? Number
                        if (subId != null && result is String) {
                            synchronized(mobileSignalLock) {
                                mobileNetworkTypes[subId.toInt()] = result
                            }
                            refreshMobilePresentations()
                        }
                        result
                    }
            }
            hookCount += typeMethods.size
        }.onFailure { error ->
            log( Log.DEBUG, logTag, "Mobile network type hook unavailable", error)
        }

        runCatching {
            val mobileViewClass = loadFirstClass(classLoader, MODERN_MOBILE_VIEW_CLASSES)
            val constructMethod = mobileViewClass.methods.firstOrNull { method ->
                method.name == "constructAndBind"
            } ?: error("ModernStatusBarMobileView.constructAndBind was not found")
            module.hook(constructMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-construct")
                .intercept { chain ->
                    val result = chain.proceed()
                    (result as? ViewGroup)?.let { root ->
                        if (presentationRequired()) {
                            registerMobilePresentation(root)
                            refreshMobilePresentations()
                        }
                    }
                    result
                }
            hookCount++

        }.onFailure { error ->
            log( Log.DEBUG, logTag, "Mobile construction hook unavailable", error)
        }

        runCatching {
            module.hook(ImageView::class.java.getMethod("setImageDrawable", Drawable::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-drawable")
                .intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.thisObject as? ImageView
                    if (view != null && isMobilePresentationSignal(view)) {
                        refreshMobilePresentations()
                    }
                    result
                }
            module.hook(ImageView::class.java.getMethod("setImageResource", Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-resource")
                .intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.thisObject as? ImageView
                    if (view != null && isMobilePresentationSignal(view)) {
                        refreshMobilePresentations()
                    }
                    result
                }
            module.hook(ImageView::class.java.getMethod("setImageTintList", ColorStateList::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-tint")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? ImageView)?.let { view ->
                        refreshMobilePresentationForView(view)
                    }
                    result
                }

            // Some HyperOS status-bar builds use a PorterDuff color filter for dark-icon
            // transitions instead of updating ImageView.imageTintList.  The replacement glyph
            // and the independent label must follow that path too. Hook every public overload so
            // vendor changes in the filter API do not leave either presentation stale.
            ImageView::class.java.methods
                .filter { it.name == "setColorFilter" }
                .distinctBy { method -> method.parameterTypes.toList() }
                .forEachIndexed { index, method ->
                    hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:mobile-color-filter-$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            (chain.thisObject as? ImageView)?.let { view ->
                                refreshMobilePresentationForView(view)
                            }
                            result
                        }
                }
            ImageView::class.java.methods
                .firstOrNull { it.name == "clearColorFilter" && it.parameterCount == 0 }
                ?.let { method ->
                    hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:mobile-clear-color-filter")
                        .intercept { chain ->
                            val result = chain.proceed()
                            (chain.thisObject as? ImageView)?.let { view ->
                                refreshMobilePresentationForView(view)
                            }
                            result
                        }
                }

            // A stateful tint can change when SystemUI refreshes the ImageView drawable state,
            // without calling setImageTintList again. Coalescing in the presentation scheduler
            // keeps this broad hook cheap while covering those transitions.
            module.hook(View::class.java.getMethod("refreshDrawableState"))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-drawable-state")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? ImageView)?.let { view ->
                        refreshMobilePresentationForView(view)
                    }
                    result
                }
            hookCount += 4
        }.onFailure { error ->
            log( Log.WARN, logTag, "Mobile drawable hooks unavailable", error)
        }

        // The original mobile_type_single TextView is the most stable rendered network-type
        // source across HyperOS builds. Mirror its text after SystemUI updates it, while keeping
        // the injected TextView out of this hook by its private tag.
        runCatching {
            module.hook(TextView::class.java.getMethod("setText", CharSequence::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-network-type-text")
                .intercept { chain ->
                    val result = chain.proceed()
                    val sourceView = chain.thisObject as? TextView
                    if (sourceView != null && sourceView.tag != INDEPENDENT_MOBILE_TYPE_TAG &&
                        mobileApplying.get() != true
                    ) {
                        val presentation = synchronized(mobileSignalLock) {
                            mobilePresentations.values.firstOrNull {
                                it.networkTypeView === sourceView
                            }
                        }
                        if (presentation != null) {
                            refreshMobilePresentations()
                        }
                    }
                    result
                }
            hookCount++
        }.onFailure { error ->
            log( Log.DEBUG, logTag, "Mobile network type text hook unavailable", error)
        }

        // In resource-variant mode SystemUI clears the signal's tint, but still supplies the
        // resolved color to mobile_type_single. Accept that update instead of overwriting it
        // with a white fallback. Keep it for builds without the native binding color flow.
        runCatching {
            TextView::class.java.methods
                .filter { it.name == "setTextColor" }
                .distinctBy { method -> method.parameterTypes.toList() }
                .forEachIndexed { index, method ->
                    hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:independent-mobile-type-color-$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val sourceView = chain.thisObject as? TextView
                            if (sourceView != null && mobileApplying.get() != true) {
                                val presentation = synchronized(mobileSignalLock) {
                                    mobilePresentations.values.firstOrNull {
                                        it.networkTypeView === sourceView
                                    }?.also {
                                        it.nativeTextColor = sourceView.currentTextColor
                                    }
                                }
                                if (presentation != null) {
                                    scheduleMobilePresentationRefresh(presentation)
                                }
                            }
                            result
                        }
                }
            hookCount++
        }.onFailure { error ->
            log( Log.DEBUG, logTag, "Independent mobile network type color hook unavailable", error)
        }

        // These callbacks update the binding flow even when image tint stays null or its
        // collectors are stopped. Read the current flow on the queued render/next attach;
        // never share a resolved color between status-bar and lockscreen roots.
        runCatching {
            val modernClass = loadFirstClass(classLoader, MODERN_MOBILE_VIEW_CLASSES)
            val colorCallbacks = modernClass.methods.filter { method ->
                when (method.name) {
                    "onDarkChangedWithContrast", "onLightDarkTintChanged" -> method.parameterCount == 3
                    "setStaticDrawableColor" -> method.parameterTypes.contentEquals(
                        arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
                    )
                    else -> false
                }
            }
            if (colorCallbacks.isEmpty()) error("Modern mobile color callbacks were not found")
            colorCallbacks.forEachIndexed { index, method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:mobile-dark-color-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val presentation = synchronized(mobileSignalLock) {
                            mobilePresentations[chain.thisObject]
                        }
                        if (presentation != null) {
                            scheduleMobilePresentationRefresh(presentation)
                        }
                        result
                    }
            }
            hookCount += colorCallbacks.size
        }.onFailure { error ->
            log( Log.DEBUG, logTag, "Mobile dark color callbacks unavailable", error)
        }

        // The modern view assigns its subscription id after inflation. This also covers builds
        // where the binder call is hidden behind a generated lambda.
        runCatching {
            val modernClass = loadFirstClass(classLoader, MODERN_MOBILE_VIEW_CLASSES)
            val setSubId = modernClass.methods.firstOrNull { method ->
                method.name == "setSubId" && method.parameterTypes.contentEquals(
                    arrayOf(Int::class.javaPrimitiveType),
                )
            } ?: error("ModernStatusBarMobileView.setSubId was not found")
            module.hook(setSubId)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-sub-id")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? ViewGroup)?.let { root ->
                        if (presentationRequired()) {
                            registerMobilePresentation(root)
                            refreshMobilePresentations()
                        }
                    }
                    result
                }
            hookCount++
        }.onFailure { error ->
            log( Log.DEBUG, logTag, "Mobile subId hook unavailable", error)
        }

        if (hookCount > 0) {
            log( Log.INFO, logTag, "Installed mobile signal hooks ($hookCount)")
        } else {
            log( Log.WARN, logTag, "No mobile signal hooks could be installed")
        }
    }

    private fun updateMobileSubscription(controller: Any) {
        val subscriptionInfo = readInstanceField(controller, "mSubscriptionInfo") ?: return
        val subscriptionId = invokeInt(subscriptionInfo, "getSubscriptionId") ?: return
        val slotIndex = invokeInt(subscriptionInfo, "getSimSlotIndex")
            ?: SubscriptionManager.getSlotIndex(subscriptionId)
        if (slotIndex < 0) return
        val currentState = readInheritedField(controller, "mCurrentState")
        val reportedDataSim = currentState?.let { readInheritedField(it, "dataSim") as? Boolean }
        val dataSim = resolveDataSim(subscriptionId, reportedDataSim)
        val dataConnected = currentState?.let { readInheritedField(it, "dataConnected") as? Boolean }
        val isDefault = currentState?.let { readInheritedField(it, "isDefault") as? Boolean }
        synchronized(mobileSignalLock) {
            mobileSubscriptions[subscriptionId] = MobileSubscription(
                dataSim = dataSim,
                dataConnected = dataConnected,
                isDefault = isDefault,
            )
        }
    }

    private fun updateMobileSubscriptions(subscriptions: List<*>?) {
        if (subscriptions == null) return
        val updated = LinkedHashMap<Int, MobileSubscription>()
        subscriptions.forEach { subscriptionInfo ->
            if (subscriptionInfo == null) return@forEach
            val subscriptionId = invokeInt(subscriptionInfo, "getSubscriptionId") ?: return@forEach
            val slotIndex = invokeInt(subscriptionInfo, "getSimSlotIndex")
                ?: SubscriptionManager.getSlotIndex(subscriptionId)
            if (slotIndex < 0) return@forEach
            val previous = synchronized(mobileSignalLock) {
                mobileSubscriptions[subscriptionId]
            }
            updated[subscriptionId] = MobileSubscription(
                dataSim = resolveDataSim(subscriptionId, previous?.dataSim),
                dataConnected = previous?.dataConnected,
                isDefault = previous?.isDefault,
            )
        }
        synchronized(mobileSignalLock) {
            mobileSubscriptions.clear()
            mobileSubscriptions.putAll(updated)
            mobileNetworkTypes.keys.retainAll(updated.keys)
        }
    }

    private fun captureMobileNetworkTypeSource(root: ViewGroup, vmImpl: Any?) {
        if (vmImpl == null) return
        val viewModel = runCatching {
            vmImpl.javaClass.methods.firstOrNull {
                it.name == "getCellProvider" && it.parameterCount == 0
            }?.invoke(vmImpl)
        }.getOrNull() ?: return
        val source = readInheritedField(viewModel, "showName") ?: return
        synchronized(mobileSignalLock) {
            mobilePresentations[root]?.networkTypeSource = source
        }
    }

    private fun captureMobileSignalLayout(presentation: MobilePresentation) {
        presentation.mobileGroup =
            findViewByEntryName(presentation.root, "mobile_group") as? ViewGroup
        presentation.mobileSignalContainer =
            findViewByEntryName(presentation.root, "mobile_signal_container") as? ViewGroup
        presentation.networkTypeView =
            findViewByEntryName(presentation.root, "mobile_type_single") as? TextView
    }

    private fun resolveDataSim(subscriptionId: Int, fallback: Boolean?): Boolean? {
        // MobileSignalController updates mCurrentState.dataSim from MobileStatus and from
        // ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED. Keep that state authoritative when it is
        // available, then fall back to the live active-data subscription for early callbacks.
        if (fallback != null) return fallback

        val activeDataSubscriptionId = runCatching {
            SubscriptionManager.getActiveDataSubscriptionId()
        }.getOrNull()
        if (activeDataSubscriptionId != null &&
            SubscriptionManager.isValidSubscriptionId(activeDataSubscriptionId)
        ) {
            return subscriptionId == activeDataSubscriptionId
        }

        val defaultDataSubscriptionId = runCatching {
            SubscriptionManager.getDefaultDataSubscriptionId()
        }.getOrNull()
        if (defaultDataSubscriptionId != null &&
            SubscriptionManager.isValidSubscriptionId(defaultDataSubscriptionId)
        ) {
            return subscriptionId == defaultDataSubscriptionId
        }
        return null
    }

    private fun ensureIndependentMobileType(presentation: MobilePresentation) {
        captureMobileSignalLayout(presentation)
        val group = presentation.mobileGroup ?: return

        val original = findViewByEntryName(presentation.root, "mobile_type_single") as? TextView
        presentation.networkTypeView = original
        val previous = presentation.independentType
        val textView = original ?: previous ?: TextView(group.context).also {
            it.tag = INDEPENDENT_MOBILE_TYPE_TAG
            it.includeFontPadding = false
            it.gravity = Gravity.CENTER_VERTICAL
            it.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            presentation.independentType = it
        }
        if (previous != null && previous !== textView) {
            restoreIndependentMobileType(presentation)
        }
        if (original != null && previous != null && previous !== original &&
            previous.tag == INDEPENDENT_MOBILE_TYPE_TAG
        ) {
            (previous.parent as? ViewGroup)?.removeView(previous)
        }
        if (textView === original && textView.tag == INDEPENDENT_MOBILE_TYPE_TAG) {
            textView.tag = null
        }
        presentation.independentType = textView
    }

    private fun captureHorizontalMargins(view: View): IntArray? =
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin)
        }

    private fun applyHorizontalMargins(
        view: View,
        original: IntArray?,
        leftOffsetPx: Int,
        rightOffsetPx: Int,
    ) {
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val baseline = original ?: return
        params.leftMargin = baseline[0] + leftOffsetPx
        params.topMargin = baseline[1]
        params.rightMargin = baseline[2] + rightOffsetPx
        params.bottomMargin = baseline[3]
        view.layoutParams = params
    }

    private fun restoreIndependentMobileType(presentation: MobilePresentation) {
        val textView = presentation.independentType ?: return
        val baselineView = presentation.savedIndependentView ?: textView
        baselineView.scaleX = 1f
        baselineView.scaleY = 1f
        presentation.savedIndependentTranslationY?.let { baselineView.translationY = it }
        presentation.savedIndependentMargins?.let { original ->
            applyHorizontalMargins(baselineView, original, 0, 0)
        }
        if (presentation.hasSavedIndependentTypeface) {
            baselineView.typeface = presentation.savedIndependentTypeface
        }
        presentation.savedIndependentView = null
        presentation.savedIndependentTypeface = null
        presentation.hasSavedIndependentTypeface = false
        presentation.savedIndependentTranslationY = null
        presentation.savedIndependentMargins = null
        val originalParent = presentation.savedIndependentParent
        if (originalParent != null && textView.parent !== originalParent) {
            (textView.parent as? ViewGroup)?.removeView(textView)
            textView.layoutParams = presentation.savedIndependentLayoutParams
            originalParent.addView(
                textView,
                presentation.savedIndependentIndex.coerceIn(0, originalParent.childCount),
            )
        }
        presentation.savedIndependentParent = null
        presentation.savedIndependentIndex = -1
        presentation.savedIndependentLayoutParams = null
    }

    private fun applyIndependentMobileTypeTypeface(presentation: MobilePresentation) {
        val textView = presentation.independentType ?: return
        if (!presentation.hasSavedIndependentTypeface) return
        if (mobilePreferences?.getBoolean(KEY_MOBILE_NETWORK_TYPE_BOLD, false) == true) {
            textView.setTypeface(presentation.savedIndependentTypeface, Typeface.BOLD)
        } else {
            textView.typeface = presentation.savedIndependentTypeface
        }
    }

    private fun applyIndependentMobileType(
        presentation: MobilePresentation,
    ) {
        val textView = presentation.independentType ?: return
        val group = presentation.mobileGroup ?: return
        val signalContainer = presentation.mobileSignalContainer
        val mode = mobilePreferences?.getInt(mobileNetworkTypeModeKey, 0)
            ?.coerceIn(0, 2) ?: 0
        val position = mobilePreferences?.getInt(KEY_MOBILE_NETWORK_TYPE_POSITION, 0)?.coerceIn(0, 1) ?: 0
        val displayLogic = mobilePreferences
            ?.getInt(KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC, 0)
            ?.coerceIn(0, 1) ?: 0
        val typeSubscriptionId = presentation.subscriptionId
        val shouldShow = mode == 1 &&
            (displayLogic == 0 || isUsingMobileData(presentation.root.context, typeSubscriptionId))

        if (mode == 1) {
            if (presentation.savedIndependentView !== textView) {
                restoreIndependentMobileType(presentation)
                presentation.savedIndependentView = textView
                presentation.savedIndependentTypeface = textView.typeface
                presentation.hasSavedIndependentTypeface = true
                presentation.savedIndependentTranslationY = textView.translationY
                presentation.savedIndependentMargins = captureHorizontalMargins(textView)
            }
            if (textView.parent !== group) {
                presentation.savedIndependentParent = textView.parent as? ViewGroup
                presentation.savedIndependentIndex = presentation.savedIndependentParent
                    ?.indexOfChild(textView) ?: -1
                presentation.savedIndependentLayoutParams = textView.layoutParams
                (textView.parent as? ViewGroup)?.removeView(textView)
                val containerIndex = signalContainer?.let(group::indexOfChild) ?: -1
                val insertIndex = if (containerIndex >= 0) containerIndex else group.childCount
                group.addView(textView, insertIndex)
            }
            val baseTranslationY = presentation.savedIndependentTranslationY ?: 0f
            val density = textView.resources.displayMetrics.density
            val scale = mobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_SCALE, 1f)
                ?.coerceIn(0.1f, 3f) ?: 1f
            val verticalOffset = mobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_VERTICAL_OFFSET, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            val leftMargin = mobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_LEFT_MARGIN, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            val rightMargin = mobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_RIGHT_MARGIN, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            textView.scaleX = scale
            textView.scaleY = scale
            textView.translationY = baseTranslationY + verticalOffset * density
            applyIndependentMobileTypeTypeface(presentation)
            applyHorizontalMargins(
                textView,
                presentation.savedIndependentMargins,
                (leftMargin * density).roundToInt(),
                (rightMargin * density).roundToInt(),
            )
        } else {
            restoreIndependentMobileType(presentation)
        }

        if (mode == 1 && signalContainer != null) {
            val containerIndex = group.indexOfChild(signalContainer)
            if (containerIndex >= 0) {
                val targetIndex = containerIndex + if (position == 0) 0 else 1
                if (group.indexOfChild(textView) != targetIndex) {
                    group.removeView(textView)
                    val currentContainerIndex = group.indexOfChild(signalContainer)
                    if (currentContainerIndex >= 0) {
                        group.addView(
                            textView,
                            (currentContainerIndex + if (position == 0) 0 else 1)
                                .coerceIn(0, group.childCount),
                        )
                    } else {
                        group.addView(textView)
                    }
                }
            }
        }

        when (mode) {
            1 -> {
                val sourceValue = readCurrentFlowValue(presentation.networkTypeSource)
                val realType = sourceValue?.toString().orEmpty().ifBlank {
                    synchronized(mobileSignalLock) {
                        mobileNetworkTypes[typeSubscriptionId].orEmpty()
                    }
                }.ifBlank {
                    presentation.networkTypeView?.text?.toString().orEmpty()
                }
                val customText = mobilePreferences
                    ?.getString(KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT, "")
                    .orEmpty()
                val displayText = customText.ifBlank { realType }
                mobileApplying.set(true)
                try {
                    textView.text = formatIndependentMobileType(
                        displayText,
                        realType,
                        mobilePreferences?.getBoolean(KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A, false) == true,
                    )
                } finally {
                    mobileApplying.remove()
                }
                applyIndependentMobileTypeTypeface(presentation)
                mobileApplying.set(true)
                try {
                    textView.setTextColor(resolveMobileSignalColor(presentation))
                } finally {
                    mobileApplying.remove()
                }
                setMobileViewVisibility(
                    textView,
                    if (shouldShow && displayText.isNotEmpty()) View.VISIBLE else View.GONE,
                )
            }
            2 -> setMobileViewVisibility(textView, View.GONE)
            else -> if (textView.tag == INDEPENDENT_MOBILE_TYPE_TAG) {
                setMobileViewVisibility(textView, View.GONE)
            }
        }
    }

    private fun formatIndependentMobileType(
        displayText: String,
        realType: String,
        shrink5gaA: Boolean,
    ): CharSequence {
        if (!shrink5gaA || !realType.equals("5GA", ignoreCase = true) || !displayText.endsWith("A")) {
            return displayText
        }
        return SpannableString(displayText).apply {
            setSpan(
                RelativeSizeSpan(0.5f),
                length - 1,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    /** Matches the mobile data state used by SystemUI's MobileState. */
    private fun isUsingMobileData(context: Context, subscriptionId: Int): Boolean {
        val cached = synchronized(mobileSignalLock) {
            mobileSubscriptions[subscriptionId]
        }
        if (cached?.dataSim != null && cached.dataConnected != null && cached.isDefault != null) {
            return cached.isDefault && cached.dataSim && cached.dataConnected
        }

        val airplaneMode = runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0,
            ) != 0
        }.getOrDefault(false)
        if (airplaneMode) return false
        if (subscriptionId != SubscriptionManager.getDefaultDataSubscriptionId()) {
            return false
        }
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    private fun readCurrentFlowValue(flow: Any?): Any? = flow?.let {
        runCatching {
            it.javaClass.methods.firstOrNull { method ->
                method.name == "getValue" && method.parameterCount == 0
            }?.invoke(it)
        }.getOrNull() ?: readInheritedField(it, "value")
    }

    private fun registerMobilePresentation(root: ViewGroup) {
        val signal = findViewByEntryName(root, "mobile_signal") as? ImageView ?: return
        val subscriptionId = invokeInt(root, "getSubId")
            ?: (readInstanceField(root, "subId") as? Number)?.toInt()
            ?: return
        if (subscriptionId < 0) return
        val presentation = synchronized(mobileSignalLock) {
            mobilePresentations[root]?.also {
                it.signal = signal
                it.subscriptionId = subscriptionId
            } ?: MobilePresentation(root, signal, subscriptionId).also {
                mobilePresentations[root] = it
            }
        }
        registerMobileNetworkStateCallback(root.context)
        captureMobileSignalLayout(presentation)
        enforceSystemMobileSignalVisibility(presentation)
        if (mobilePreferences?.getInt(mobileNetworkTypeModeKey, 0) == 1) {
            ensureIndependentMobileType(presentation)
        }
        if (!presentation.attachListenerInstalled) {
            root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    synchronized(mobileSignalLock) { mobilePresentations[root] = presentation }
                    scheduleMobilePresentationRefresh(presentation)
                }

                override fun onViewDetachedFromWindow(view: View) {
                    synchronized(mobileSignalLock) {
                        if (mobilePresentations[root] === presentation) mobilePresentations.remove(root)
                    }
                }
            })
            presentation.attachListenerInstalled = true
        }
        requestMobileParentLayout(root)
    }

    private fun registerMobileNetworkStateCallback(
        context: Context,
    ) {
        synchronized(mobileSignalLock) {
            if (mobileNetworkCallbackRegistered) return
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshMobilePresentations()
                }

                override fun onLost(network: Network) {
                    refreshMobilePresentations()
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    refreshMobilePresentations()
                }
            }
            runCatching {
                connectivity.registerDefaultNetworkCallback(callback)
                mobileNetworkCallbackRegistered = true
            }.onFailure { error ->
                log( Log.DEBUG, logTag, "Mobile network state callback unavailable", error)
            }
        }
    }

    private fun isMobilePresentationSignal(view: ImageView): Boolean {
        if (mobileApplying.get() == true) return false
        return synchronized(mobileSignalLock) {
            mobilePresentations.values.any { it.signal === view }
        }
    }

    fun isIndependentMobileTypeView(view: View?): Boolean {
        if (view == null) return false
        return synchronized(mobileSignalLock) {
            mobilePresentations.values.any { it.independentType === view }
        }
    }

    private fun enforceSystemMobileSignalVisibility(presentation: MobilePresentation) {
        val mode = mobilePreferences
            ?.getInt(KEY_MOBILE_SIGNAL_HIDE_MODE, 0)
            ?.coerceIn(0, 2) ?: 0
        if (mode == 0) return
        val target = presentation.mobileSignalContainer ?: presentation.signal
        if (shouldHideSystemMobileSignal(target, mode)) {
            // The binder may have made the container visible before the presentation was
            // registered. Apply the setting once so the first state update is not required.
            target.visibility = View.GONE
        }
    }

    fun shouldHideSystemMobileSignal(view: View?, configuredMode: Int): Boolean {
        val mode = configuredMode.coerceIn(0, 2)
        if (mode == 0 || view == null) return false
        val presentation = synchronized(mobileSignalLock) {
            mobilePresentations.values.firstOrNull { presentation ->
                presentation.signal === view || isDescendantOf(view, presentation.root)
            }
        } ?: return mode == 2
        if (mode == 2) return true
        val cachedDataSim = synchronized(mobileSignalLock) {
            mobileSubscriptions[presentation.subscriptionId]?.dataSim
        }
        val dataSim = resolveDataSim(presentation.subscriptionId, cachedDataSim)
        // If SystemUI has not reported the state for this subscription yet, keep the
        // icon visible instead of hiding the wrong SIM during initialization.
        return dataSim == false
    }

    private fun isDescendantOf(view: View, root: ViewGroup): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === root) return true
            current = current.parent as? View
        }
        return false
    }

    private fun refreshMobilePresentations() {
        val presentations = synchronized(mobileSignalLock) {
            mobilePresentations.values.toList()
        }
        presentations.forEach { scheduleMobilePresentationRefresh(it) }
    }

    private fun refreshMobilePresentationForView(view: ImageView) {
        val presentation = synchronized(mobileSignalLock) {
            mobilePresentations.values.firstOrNull { it.signal === view }
        } ?: return
        scheduleMobilePresentationRefresh(presentation)
    }

    /**
     * Binder callbacks run before their status-bar root joins the window.  Posting from that
     * phase is not reliable: a View can discard the callback before it is attached.  The attach
     * listener registered above performs the first render; this helper only schedules work for
     * roots that can receive it and coalesces later signal updates to one callback per root.
     */
    private fun scheduleMobilePresentationRefresh(
        presentation: MobilePresentation,
    ) {
        if (!presentation.root.isAttachedToWindow) return
        val shouldPost = synchronized(mobileSignalLock) {
            if (presentation.refreshPending) false else {
                presentation.refreshPending = true
                true
            }
        }
        if (!shouldPost) return
        presentation.root.post {
            try {
                if (presentation.root.isAttachedToWindow) applyIndependentMobileType(presentation)
            } finally {
                synchronized(mobileSignalLock) { presentation.refreshPending = false }
            }
        }
    }

    private fun requestMobileParentLayout(root: View) {
        (root.parent as? View)?.requestLayout()
    }

    private fun loadFirstClass(classLoader: ClassLoader, classNames: Array<String>): Class<*> {
        var lastError: Throwable? = null
        classNames.forEach { className ->
            try {
                return classLoader.loadClass(className)
            } catch (error: Throwable) {
                lastError = error
            }
        }
        throw ClassNotFoundException(classNames.joinToString(), lastError)
    }

    private fun setMobileViewVisibility(view: View, visibility: Int) {
        view.visibility = visibility
    }

    private fun invokeInt(target: Any, methodName: String): Int? = runCatching {
        (target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 }
            ?.invoke(target) as? Number)?.toInt()
    }.getOrNull()

    private fun findViewByEntryName(root: ViewGroup, entryName: String): View? {
        val id = runCatching { root.resources.getIdentifier(entryName, "id", systemUiPackageName) }.getOrDefault(0)
        return if (id != 0) root.findViewById(id) else null
    }

    /**
     * Read the binding's current region-resolved color, including resource-variant mode
     * where the stock signal intentionally has no tint/filter. Read fields through the
     * existing helper because SystemUI's Kotlin classes have a different ClassLoader.
     */
    private fun resolveNativeMobileSignalColor(presentation: MobilePresentation): Int? {
        val value = readCurrentFlowValue(presentation.signalColorSource) ?: return null
        return (readInheritedField(value, "third") as? Number)?.toInt()
    }

    private fun resolveMobileSignalColor(presentation: MobilePresentation): Int {
        resolveNativeMobileSignalColor(presentation)?.let { return it }
        val signal = presentation.signal
        val state = signal.drawableState
        val tint = signal.imageTintList ?: resolveDrawableTintList(signal.drawable)
        val tintedColor = tint?.getColorForState(state, tint.defaultColor)
        val filter = signal.colorFilter ?: signal.drawable?.colorFilter
        val filteredColor = resolveColorFilterColor(filter)
        return filteredColor ?: tintedColor ?: presentation.nativeTextColor
            ?: presentation.networkTypeView?.currentTextColor ?: Color.WHITE
    }

    private fun resolveMobileSignalColorFilter(signal: ImageView): ColorFilter? =
        signal.colorFilter ?: signal.drawable?.colorFilter

    private fun resolveDrawableTintList(drawable: Drawable?): ColorStateList? = drawable?.let {
        runCatching {
            it.javaClass.getMethod("getTintList").invoke(it) as? ColorStateList
        }.getOrNull()
    }

    private fun resolveColorFilterColor(filter: ColorFilter?): Int? {
        if (filter == null) return null
        return runCatching {
            filter.javaClass.getMethod("getColor").invoke(filter) as? Int
        }.getOrNull()
    }

    companion object {
        private const val INDEPENDENT_MOBILE_TYPE_TAG = "hyper_system_ui_hook.independent_mobile_type"
        private const val MOBILE_ICON_BINDER_CLASS =
            "com.android.systemui.statusbar.pipeline.mobile.ui.binder.MiuiMobileIconBinder"
        private val MOBILE_ICON_BINDER_CLASSES = arrayOf(
            MOBILE_ICON_BINDER_CLASS,
            "com.android.systemui.statusbar.pipeline.mobile.p130ui.binder.MiuiMobileIconBinder",
        )
        private val MODERN_MOBILE_VIEW_CLASSES = arrayOf(
            "com.android.systemui.statusbar.pipeline.mobile.ui.view.ModernStatusBarMobileView",
            "com.android.systemui.statusbar.pipeline.mobile.p130ui.view.ModernStatusBarMobileView",
        )
        private val mobileSignalLock = Any()
        private var mobilePreferences: SharedPreferences? = null
        private var mobilePreferenceChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        private var mobilePreferenceListenerRegistered = false
        private var mobileNetworkCallbackRegistered = false
        private val mobileSubscriptions = LinkedHashMap<Int, MobileSubscription>()
        private val mobileNetworkTypes = LinkedHashMap<Int, String>()
        private val mobilePresentations = WeakHashMap<ViewGroup, MobilePresentation>()
        private val mobileApplying = ThreadLocal<Boolean>()
    }
}
