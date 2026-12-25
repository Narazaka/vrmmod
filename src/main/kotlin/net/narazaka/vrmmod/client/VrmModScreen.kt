package net.narazaka.vrmmod.client

import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.narazaka.vrmmod.VrmMod
import net.narazaka.vrmmod.animation.AnimationConfig
import net.narazaka.vrmmod.render.VrmPlayerManager
import net.narazaka.vrmmod.vroidhub.*
import java.io.File
import java.util.concurrent.CompletableFuture

/**
 * Main Screen for VRM Mod with tabbed interface.
 * Tab 1: Settings (model path, animation, first-person mode)
 * Tab 2: VRoid Hub (login, model selection, license display)
 */
class VrmModScreen(private val parent: Screen?) : Screen(Component.translatable("vrmmod.menu.title")) {

    private enum class Tab { SETTINGS, VROID_HUB }

    private enum class VRoidHubState {
        NOT_STARTED, LOADING, NOT_CONFIGURED, LOGIN, LOGGING_IN, LOGGED_IN, ERROR,
    }

    // --- Tab state ---
    private var activeTab = Tab.SETTINGS

    // --- Settings state ---
    private var modelPathInput: EditBox? = null
    private var animDirInput: EditBox? = null
    private var useVrmaToggle: CycleButton<Boolean>? = null
    private var firstPersonButton: CycleButton<FirstPersonMode>? = null
    private var modelSourceButton: CycleButton<ModelSource>? = null
    private var avatarScaleInput: EditBox? = null
    private var matchMcEyeHeightToggle: CycleButton<Boolean>? = null
    private var heldItemScaleInput: EditBox? = null
    private var heldItemOffsetXInput: EditBox? = null
    private var heldItemOffsetYInput: EditBox? = null
    private var heldItemOffsetZInput: EditBox? = null
    private var heldItemFirstPersonToggle: CycleButton<Boolean>? = null
    private var heldItemThirdPersonToggle: CycleButton<Boolean>? = null
    private var fpAllBothAsAutoToggle: CycleButton<Boolean>? = null
    private var fpForceAutoRemovalToggle: CycleButton<Boolean>? = null
    private var normalModeButton: CycleButton<net.narazaka.vrmmod.animation.NormalMode>? = null
    private var useDegenerateQuadRenderTypeToggle: CycleButton<Boolean>? = null
    private var useShadeColorTintToggle: CycleButton<Boolean>? = null
    private var shareOwnModelToggle: CycleButton<Boolean>? = null
    private var showOtherPlayerModelsToggle: CycleButton<Boolean>? = null
    private var showR18ModelsToggle: CycleButton<Boolean>? = null
    private var maxOtherPlayerModelsInput: EditBox? = null
    private var maxOtherPlayerModelMegabytesInput: EditBox? = null
    private var vroidHubCacheTtlInput: EditBox? = null

    // --- VRoid Hub state ---
    private var vroidHubState = VRoidHubState.NOT_STARTED
    private var errorMessage = ""
    private var vroidConfig = VRoidHubConfig()
    private var authSession: AuthSession? = null
    private var codeInput: EditBox? = null
    private var modelLists = ApiResponseCache()
    private val userName get() = modelLists.userName
    private val heartModels get() = modelLists.hearts
    private val myModels get() = modelLists.accountModels
    private var selectedModel: CharacterModel? = null
    private var scrollOffset = 0
    private var detailScrollOffset = 0
    private var detailTotalLines = 0
    private var detailVisibleLines = 0
    private var useModelButton: Button? = null
    private var loginUrl = ""

    private val configDir get() = Minecraft.getInstance().gameDirectory.resolve("config")

    override fun init() {
        buildWidgets()
    }

    private fun buildWidgets() {
        clearWidgets()
        modelPathInput = null; animDirInput = null; codeInput = null; useModelButton = null

        // --- Tab bar ---
        val tabY = 4
        addRenderableWidget(
            Button.builder(Component.translatable("vrmmod.menu.settings")) { _ ->
                if (activeTab != Tab.SETTINGS) { activeTab = Tab.SETTINGS; buildWidgets() }
            }.bounds(5, tabY, 80, 16).build().also { it.active = activeTab != Tab.SETTINGS }
        )
        vroidConfig = VRoidHubConfig.load(configDir.toPath())
        if (vroidConfig.isAvailable) {
            addRenderableWidget(
                Button.builder(Component.translatable("vrmmod.menu.vroidhub")) { _ ->
                    if (activeTab != Tab.VROID_HUB) {
                        activeTab = Tab.VROID_HUB
                        if (vroidHubState == VRoidHubState.NOT_STARTED) initVRoidHub() else buildWidgets()
                    }
                }.bounds(90, tabY, 80, 16).build().also { it.active = activeTab != Tab.VROID_HUB }
            )
        }

        // --- Close button ---
        addRenderableWidget(
            Button.builder(Component.translatable("vrmmod.vroidhub.close")) { _ -> onClose() }
                .bounds(width - 65, height - 26, 60, 20).build()
        )

        when (activeTab) {
            Tab.SETTINGS -> buildSettingsWidgets()
            Tab.VROID_HUB -> buildVRoidHubWidgets()
        }
    }

    // ========================================================================
    // Settings Tab
    // ========================================================================

    private fun buildSettingsWidgets() {
        val config = VrmModConfig.load(configDir)
        val animConfig = AnimationConfig.load(configDir)

        val list = VrmSettingsList(minecraft!!, width, height - 24 - 30, 24)

        modelSourceButton = CycleButton.builder<ModelSource> { source ->
            Component.translatable("vrmmod.config.model_source.${source.name.lowercase()}")
        }.withValues(*ModelSource.entries.toTypedArray())
            .withInitialValue(config.modelSource)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.model_source"))

        modelPathInput = EditBox(font, 0, 0, 100, 18, Component.translatable("vrmmod.config.model_path")).also {
            it.setMaxLength(1024)
            it.value = config.localModelPath ?: ""
        }

        animDirInput = EditBox(font, 0, 0, 100, 18, Component.translatable("vrmmod.config.animation_dir")).also {
            it.setMaxLength(1024)
            it.value = config.animationDir ?: ""
        }

        useVrmaToggle = CycleButton.onOffBuilder(config.useVrmaAnimation)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.use_vrma"))

        firstPersonButton = CycleButton.builder<FirstPersonMode> { mode ->
            Component.translatable("vrmmod.config.first_person_mode.${mode.name.lowercase()}")
        }.withValues(*FirstPersonMode.entries.toTypedArray())
            .withInitialValue(config.firstPersonMode)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.first_person_mode"))

        // General category
        list.addCategory(Component.translatable("vrmmod.config.category.general"))
        list.addWidgetRow(Component.translatable("vrmmod.config.model_source"), Component.translatable("vrmmod.config.model_source.tooltip"), modelSourceButton!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.model_path"), Component.translatable("vrmmod.config.model_path.tooltip"), modelPathInput!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.animation_dir"), Component.translatable("vrmmod.config.animation_dir.tooltip"), animDirInput!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.use_vrma"), Component.translatable("vrmmod.config.use_vrma.tooltip"), useVrmaToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.first_person_mode"), Component.translatable("vrmmod.config.first_person_mode.tooltip"), firstPersonButton!!)

        // Avatar scale settings
        avatarScaleInput = EditBox(font, 0, 0, 100, 18, Component.literal("Scale")).also {
            it.setMaxLength(10)
            it.value = animConfig.avatarScale.toString()
        }
        val avatarScaleResetButton = Button.builder(Component.translatable("vrmmod.config.reset")) { _ ->
            avatarScaleInput?.value = "1.0"
        }.bounds(0, 0, 50, 18).build()

        matchMcEyeHeightToggle = CycleButton.onOffBuilder(animConfig.matchMcEyeHeight)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.match_mc_eye_height"))

        // Held item settings
        heldItemScaleInput = EditBox(font, 0, 0, 100, 18, Component.literal("Scale")).also {
            it.setMaxLength(10)
            it.value = animConfig.heldItemScale.toString()
        }
        val scaleResetButton = Button.builder(Component.translatable("vrmmod.config.reset")) { _ ->
            heldItemScaleInput?.value = "0.67"
        }.bounds(0, 0, 50, 18).build()

        val offset = animConfig.heldItemOffset
        heldItemOffsetXInput = EditBox(font, 0, 0, 100, 18, Component.literal("X")).also {
            it.setMaxLength(10)
            it.value = offset.getOrElse(0) { 0f }.toString()
        }
        heldItemOffsetYInput = EditBox(font, 0, 0, 100, 18, Component.literal("Y")).also {
            it.setMaxLength(10)
            it.value = offset.getOrElse(1) { 0.0625f }.toString()
        }
        heldItemOffsetZInput = EditBox(font, 0, 0, 100, 18, Component.literal("Z")).also {
            it.setMaxLength(10)
            it.value = offset.getOrElse(2) { -0.125f }.toString()
        }
        val offsetResetButton = Button.builder(Component.translatable("vrmmod.config.reset")) { _ ->
            heldItemOffsetXInput?.value = "0.0"
            heldItemOffsetYInput?.value = "0.0625"
            heldItemOffsetZInput?.value = "-0.125"
        }.bounds(0, 0, 50, 18).build()

        heldItemFirstPersonToggle = CycleButton.onOffBuilder(animConfig.heldItemFirstPerson)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.held_item_first_person"))

        heldItemThirdPersonToggle = CycleButton.onOffBuilder(animConfig.heldItemThirdPerson)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.held_item_third_person"))

        fpAllBothAsAutoToggle = CycleButton.onOffBuilder(animConfig.firstPersonAllBothAsAuto)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.fp_all_both_as_auto"))

        fpForceAutoRemovalToggle = CycleButton.onOffBuilder(animConfig.firstPersonForceAutoRemoval)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.fp_force_auto_removal"))

        normalModeButton = CycleButton.builder<net.narazaka.vrmmod.animation.NormalMode> { mode ->
            Component.translatable("vrmmod.config.normal_mode.${mode.name.lowercase()}")
        }.withValues(*net.narazaka.vrmmod.animation.NormalMode.entries.toTypedArray())
            .withInitialValue(animConfig.normalMode)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.normal_mode"))

        useShadeColorTintToggle = CycleButton.onOffBuilder(animConfig.useShadeColorTint)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.use_shade_color_tint"))

        useDegenerateQuadRenderTypeToggle = CycleButton.onOffBuilder(animConfig.useDegenerateQuadRenderType)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.use_degenerate_quad_render_type"))

        // Display category
        list.addCategory(Component.translatable("vrmmod.config.category.display"))
        list.addWidgetRow(Component.translatable("vrmmod.config.avatar_scale"), Component.translatable("vrmmod.config.avatar_scale.tooltip"), avatarScaleInput!!, avatarScaleResetButton)
        list.addWidgetRow(Component.translatable("vrmmod.config.match_mc_eye_height"), Component.translatable("vrmmod.config.match_mc_eye_height.tooltip"), matchMcEyeHeightToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.held_item_scale"), Component.translatable("vrmmod.config.held_item_scale.tooltip"), heldItemScaleInput!!, scaleResetButton)
        list.addWidgetRow(Component.translatable("vrmmod.config.held_item_offset"), Component.translatable("vrmmod.config.held_item_offset.tooltip"), heldItemOffsetXInput!!, heldItemOffsetYInput!!, heldItemOffsetZInput!!, offsetResetButton)
        list.addWidgetRow(Component.translatable("vrmmod.config.held_item_first_person"), Component.translatable("vrmmod.config.held_item_first_person.tooltip"), heldItemFirstPersonToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.held_item_third_person"), Component.translatable("vrmmod.config.held_item_third_person.tooltip"), heldItemThirdPersonToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.fp_all_both_as_auto"), Component.translatable("vrmmod.config.fp_all_both_as_auto.tooltip"), fpAllBothAsAutoToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.fp_force_auto_removal"), Component.translatable("vrmmod.config.fp_force_auto_removal.tooltip"), fpForceAutoRemovalToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.normal_mode"), Component.translatable("vrmmod.config.normal_mode.tooltip"), normalModeButton!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.use_shade_color_tint"), Component.translatable("vrmmod.config.use_shade_color_tint.tooltip"), useShadeColorTintToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.use_degenerate_quad_render_type"), Component.translatable("vrmmod.config.use_degenerate_quad_render_type.tooltip"), useDegenerateQuadRenderTypeToggle!!)

        shareOwnModelToggle = CycleButton.onOffBuilder(config.shareOwnModel)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.share_own_model"))

        showOtherPlayerModelsToggle = CycleButton.onOffBuilder(config.showOtherPlayerModels)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.show_other_player_models"))

        showR18ModelsToggle = CycleButton.onOffBuilder(config.showR18Models)
            .displayOnlyValue()
            .create(0, 0, 100, 20, Component.translatable("vrmmod.config.show_r18_models"))

        maxOtherPlayerModelsInput = EditBox(font, 0, 0, 100, 18, Component.translatable("vrmmod.config.max_other_player_models")).also {
            it.setMaxLength(10)
            it.value = config.maxOtherPlayerModels.toString()
        }

        maxOtherPlayerModelMegabytesInput = EditBox(font, 0, 0, 100, 18, Component.translatable("vrmmod.config.max_other_player_model_mb")).also {
            it.setMaxLength(10)
            it.value = config.maxOtherPlayerModelMegabytes.toString()
        }

        // Multiplayer category
        list.addCategory(Component.translatable("vrmmod.config.category.multiplayer"))
        list.addWidgetRow(Component.translatable("vrmmod.config.share_own_model"), Component.translatable("vrmmod.config.share_own_model.tooltip"), shareOwnModelToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.show_other_player_models"), Component.translatable("vrmmod.config.show_other_player_models.tooltip"), showOtherPlayerModelsToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.show_r18_models"), Component.translatable("vrmmod.config.show_r18_models.tooltip"), showR18ModelsToggle!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.max_other_player_models"), Component.translatable("vrmmod.config.max_other_player_models.tooltip"), maxOtherPlayerModelsInput!!)
        list.addWidgetRow(Component.translatable("vrmmod.config.max_other_player_model_mb"), Component.translatable("vrmmod.config.max_other_player_model_mb.tooltip"), maxOtherPlayerModelMegabytesInput!!)

        // VRoid Hub category
        if (vroidConfig.isAvailable) {
            list.addCategory(Component.translatable("vrmmod.vroidhub.title"))
            vroidHubCacheTtlInput = EditBox(font, 0, 0, 60, 20, Component.translatable("vrmmod.config.vroidhub_cache_ttl")).also {
                it.value = config.vroidHubCacheTtlMinutes.toString()
            }
            list.addWidgetRow(Component.translatable("vrmmod.config.vroidhub_cache_ttl"), Component.translatable("vrmmod.config.vroidhub_cache_ttl.tooltip"), vroidHubCacheTtlInput!!)
        }

        addRenderableWidget(list)

        addRenderableWidget(
            Button.builder(Component.translatable("vrmmod.config.save")) { _ -> saveSettings() }
                .bounds(5, height - 26, 100, 20).build()
        )
    }

    private fun saveSettings() {
        val oldConfig = VrmModConfig.load(configDir)
        val newConfig = oldConfig.copy(
            localModelPath = modelPathInput?.value?.ifBlank { null },
            animationDir = animDirInput?.value?.ifBlank { null },
            useVrmaAnimation = useVrmaToggle?.value ?: true,
            firstPersonMode = firstPersonButton?.value ?: FirstPersonMode.VRM_MC_CAMERA,
            modelSource = modelSourceButton?.value ?: ModelSource.LOCAL,
            vroidHubCacheTtlMinutes = vroidHubCacheTtlInput?.value?.toIntOrNull() ?: oldConfig.vroidHubCacheTtlMinutes,
            shareOwnModel = shareOwnModelToggle?.value ?: oldConfig.shareOwnModel,
            showOtherPlayerModels = showOtherPlayerModelsToggle?.value ?: oldConfig.showOtherPlayerModels,
            showR18Models = showR18ModelsToggle?.value ?: oldConfig.showR18Models,
            maxOtherPlayerModels = maxOtherPlayerModelsInput?.value?.toIntOrNull()?.coerceIn(0, 100)
                ?: oldConfig.maxOtherPlayerModels,
            maxOtherPlayerModelMegabytes = maxOtherPlayerModelMegabytesInput?.value?.toIntOrNull()?.coerceIn(1, 500)
                ?: oldConfig.maxOtherPlayerModelMegabytes,
        )
        VrmModClient.applyConfig(newConfig)

        // Save held item settings to animation config
        val animConfig = AnimationConfig.load(configDir)
        val newAnimConfig = animConfig.copy(
            avatarScale = avatarScaleInput?.value?.toFloatOrNull() ?: 1.0f,
            matchMcEyeHeight = matchMcEyeHeightToggle?.value ?: false,
            heldItemScale = heldItemScaleInput?.value?.toFloatOrNull() ?: 0.67f,
            heldItemOffset = listOf(
                heldItemOffsetXInput?.value?.toFloatOrNull() ?: 0f,
                heldItemOffsetYInput?.value?.toFloatOrNull() ?: 0.0625f,
                heldItemOffsetZInput?.value?.toFloatOrNull() ?: -0.125f,
            ),
            heldItemFirstPerson = heldItemFirstPersonToggle?.value ?: true,
            heldItemThirdPerson = heldItemThirdPersonToggle?.value ?: true,
            firstPersonAllBothAsAuto = fpAllBothAsAutoToggle?.value ?: true,
            firstPersonForceAutoRemoval = fpForceAutoRemovalToggle?.value ?: false,
            normalMode = normalModeButton?.value ?: net.narazaka.vrmmod.animation.NormalMode.AUTO,
            useShadeColorTint = useShadeColorTintToggle?.value ?: false,
            useDegenerateQuadRenderType = useDegenerateQuadRenderTypeToggle?.value ?: false,
        )
        AnimationConfig.save(configDir, newAnimConfig)

        reloadModel(newConfig)
        VrmMod.logger.info("Settings applied")
    }

    private fun reloadModel(config: VrmModConfig) {
        OwnVRoidHubModel.resume()
        ModelSharing.resume()
        val player = Minecraft.getInstance().player ?: return
        VrmPlayerManager.unload(player.uuid)
        when (config.modelSource) {
            ModelSource.LOCAL -> {
                val file = config.resolveModelFile()
                if (file != null && file.exists()) {
                    val animDir = if (config.useVrmaAnimation) config.animationDir?.let { File(it) } else null
                    val animationConfig = AnimationConfig.load(configDir)
                    VrmPlayerManager.loadLocal(player.uuid, file, animDir, animationConfig, config.useVrmaAnimation)
                }
            }
            ModelSource.VROID_HUB -> OwnVRoidHubModel.load(player.uuid)
        }
    }

    // ========================================================================
    // VRoid Hub Tab
    // ========================================================================

    private fun initVRoidHub() {
        if (!vroidConfig.isAvailable) {
            showVRoidHubState(VRoidHubState.NOT_CONFIGURED)
            return
        }
        loadModels()
    }

    /** Leaves the settings tab as it is, because rebuilding it would discard unsaved input. */
    private fun showVRoidHubState(state: VRoidHubState) {
        vroidHubState = state
        if (activeTab == Tab.VROID_HUB) buildWidgets()
    }

    private fun loadModels(forceRefresh: Boolean = false) = fetchModelLists(forceRefresh, onFailed = ::showError) {
        modelLists = it
        selectedModel = null; scrollOffset = 0; showVRoidHubState(VRoidHubState.LOGGED_IN)
    }

    /** Shows the login instead of calling [onFailed] if VRoid Hub does not accept the token. */
    private fun fetchModelLists(forceRefresh: Boolean, onFailed: (Throwable) -> Unit, onFetched: (ApiResponseCache) -> Unit) {
        // A button that was removed keeps the focus, so a key can still press it while loading or at the login.
        if (vroidHubState == VRoidHubState.LOADING || vroidHubState == VRoidHubState.LOGIN) return
        showVRoidHubState(VRoidHubState.LOADING)
        val config = vroidConfig
        val tokenDir = configDir.toPath()
        val gameDir = Minecraft.getInstance().gameDirectory.toPath()
        val ttlMinutes = VrmModClient.currentConfig.vroidHubCacheTtlMinutes
        val fetch = CompletableFuture.supplyAsync({
            VRoidHubAuth.withToken(tokenDir, config) {
                if (forceRefresh) VRoidHubModelCache.fetchApiCache(gameDir, tokenDir, it)
                else VRoidHubModelCache.loadOrFetchApiCache(gameDir, tokenDir, it, ttlMinutes)
            }
        }, Util.ioPool())
        ModelSharing.onFetchingModelLists(fetch)
        fetch.thenAccept { result ->
            Minecraft.getInstance().execute {
                result.onSuccess(onFetched).onFailure { e ->
                    if (failureKind(e) == FailureKind.UNAUTHORIZED) {
                        val reason = if (e is NotLoggedInException) e.cause else e
                        reason?.let { VrmMod.logger.warn("VRoid Hub did not accept the token", it) }
                        setupLoginState()
                    } else onFailed(e)
                }
            }
        }
    }

    private fun showError(e: Throwable) {
        VrmMod.logger.warn("VRoid Hub login or token refresh failed", e)
        errorMessage = e.message ?: "Unknown"
        showVRoidHubState(VRoidHubState.ERROR)
    }

    private fun setupLoginState() {
        val (url, session) = VRoidHubAuth.buildAuthorizeUrl(vroidConfig)
        authSession = session
        loginUrl = url
        showVRoidHubState(VRoidHubState.LOGIN)
    }

    private fun buildVRoidHubWidgets() {
        when (vroidHubState) {
            VRoidHubState.LOGIN -> {
                addRenderableWidget(
                    Button.builder(Component.translatable("vrmmod.vroidhub.login_button")) { _ ->
                        Util.getPlatform().openUri(loginUrl)
                    }.bounds(width / 2 - 100, height / 2 - 40, 200, 20).build()
                )
                codeInput = EditBox(font, width / 2 - 100, height / 2, 200, 20, Component.translatable("vrmmod.vroidhub.authenticate")).also {
                    it.setHint(Component.translatable("vrmmod.vroidhub.code_hint"))
                    it.setMaxLength(256)
                    addRenderableWidget(it)
                }
                addRenderableWidget(
                    Button.builder(Component.translatable("vrmmod.vroidhub.authenticate")) { _ ->
                        val code = codeInput?.value?.trim() ?: ""
                        if (code.isNotBlank() && authSession != null) {
                            showVRoidHubState(VRoidHubState.LOGGING_IN)
                            exchangeToken(code)
                        }
                    }.bounds(width / 2 - 100, height / 2 + 30, 200, 20).build()
                )
            }
            VRoidHubState.LOGGED_IN -> {
                val allModels = getAllDisplayModels()
                val listTop = 52
                val itemHeight = 22
                val visibleCount = (height - 100) / itemHeight

                for (i in scrollOffset until minOf(scrollOffset + visibleCount, allModels.size)) {
                    val model = allModels[i]
                    val label = buildModelLabel(model)
                    val y = listTop + (i - scrollOffset) * itemHeight
                    addRenderableWidget(
                        Button.builder(Component.literal(label.take(35))) { _ ->
                            selectedModel = model
                            detailScrollOffset = 0
                            useModelButton?.active = true
                        }.bounds(5, y, width / 2 - 10, 20).build()
                    )
                }

                if (scrollOffset > 0) {
                    addRenderableWidget(Button.builder(Component.literal("▲")) { _ ->
                        scrollOffset = maxOf(0, scrollOffset - 5); buildWidgets()
                    }.bounds(width / 2 - 20, listTop - 18, 20, 16).build())
                }
                if (scrollOffset + visibleCount < allModels.size) {
                    addRenderableWidget(Button.builder(Component.literal("▼")) { _ ->
                        scrollOffset = minOf(allModels.size - 1, scrollOffset + 5); buildWidgets()
                    }.bounds(width / 2 - 20, height - 48, 20, 16).build())
                }

                useModelButton = Button.builder(Component.translatable("vrmmod.vroidhub.use_model")) { _ ->
                    selectedModel?.let { onModelConfirmed(it) }
                }.bounds(5, height - 26, 200, 20).build().also {
                    it.active = false; addRenderableWidget(it)
                }

                addRenderableWidget(
                    Button.builder(Component.translatable("vrmmod.vroidhub.refresh")) { _ -> loadModels(forceRefresh = true) }
                        .bounds(210, height - 26, 60, 20).build()
                )

                addRenderableWidget(
                    Button.builder(Component.translatable("vrmmod.vroidhub.logout")) { _ ->
                        VRoidHubAuth.loadToken(configDir.toPath())?.let { token ->
                            CompletableFuture.runAsync({ VRoidHubAuth.revokeToken(vroidConfig, token.accessToken) }, Util.ioPool())
                        }
                        VRoidHubAuth.deleteToken(configDir.toPath())
                        VRoidHubModelCache.deleteApiCache(Minecraft.getInstance().gameDirectory.toPath())
                        ModelSharing.refreshAccount()
                        setupLoginState()
                    }.bounds(275, height - 26, 60, 20).build()
                )
            }
            VRoidHubState.ERROR -> {
                addRenderableWidget(
                    Button.builder(Component.translatable("vrmmod.vroidhub.refresh")) { _ -> loadModels() }
                        .bounds(width / 2 - 30, height / 2 + 20, 60, 20).build()
                )
            }
            else -> {}
        }
    }

    // ========================================================================
    // Render
    // ========================================================================

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)

        if (!VrmModClient.isConfigSaved) {
            val lines = font.split(Component.translatable("vrmmod.config.save_failed"), width - 180)
            lines.forEachIndexed { i, line -> guiGraphics.drawString(font, line, 175, 3 + i * font.lineHeight, 0xFF6666) }
        }

        when (activeTab) {
            Tab.SETTINGS -> {
                // List renders itself via VrmSettingsList
            }
            Tab.VROID_HUB -> renderVRoidHub(guiGraphics)
        }
    }

    private fun renderVRoidHub(guiGraphics: GuiGraphics) {
        ModelSharing.shownBlocker()?.let { blocker ->
            val lines = font.split(Component.translatable(blocker.messageKey), width / 2 - 10)
            lines.forEachIndexed { i, line -> guiGraphics.drawString(font, line, width / 2 + 5, 34 + i * font.lineHeight, 0xFFAA00) }
        }

        when (vroidHubState) {
            VRoidHubState.NOT_CONFIGURED -> {
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.not_configured"), width / 2, height / 2 - 20, 0xFF6666)
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.not_configured.hint1"), width / 2, height / 2, 0xAAAAAA)
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.not_configured.hint2"), width / 2, height / 2 + 12, 0xAAAAAA)
            }
            VRoidHubState.NOT_STARTED, VRoidHubState.LOADING -> {
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.loading"), width / 2, height / 2, 0xAAAAAA)
            }
            VRoidHubState.LOGIN -> {
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.login_title"), width / 2, height / 2 - 60, 0xFFFFFF)
            }
            VRoidHubState.LOGGING_IN -> {
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.authenticating"), width / 2, height / 2, 0xAAAAAA)
            }
            VRoidHubState.LOGGED_IN -> {
                if (userName.isNotBlank()) {
                    guiGraphics.drawString(font, Component.translatable("vrmmod.vroidhub.logged_in", userName), 5, 22, 0x66FF66)
                }
                val allModels = getAllDisplayModels()
                guiGraphics.drawString(font, Component.translatable("vrmmod.vroidhub.models_count", allModels.size), 5, 34, 0xAAAAAA)
                renderModelDetails(guiGraphics)

                val hasScrolledToBottom = selectedModel != null &&
                    (detailTotalLines <= detailVisibleLines || detailScrollOffset + detailVisibleLines >= detailTotalLines)
                useModelButton?.active = hasScrolledToBottom
                if (selectedModel != null && useModelButton?.active == false) {
                    guiGraphics.drawString(font, Component.translatable("vrmmod.vroidhub.scroll_to_agree"), 5, height - 38, 0xAAAA00)
                }
            }
            VRoidHubState.ERROR -> {
                guiGraphics.drawCenteredString(font, Component.translatable("vrmmod.vroidhub.error", errorMessage), width / 2, height / 2, 0xFF6666)
            }
        }
    }

    private fun renderModelDetails(guiGraphics: GuiGraphics) {
        val model = selectedModel ?: return
        val detailX = width / 2 + 5
        val detailTop = 52
        val detailBottom = height - 34

        data class DetailLine(val text: Component, val color: Int)
        val lines = mutableListOf<DetailLine>()

        lines.add(DetailLine(Component.literal(model.character?.name ?: "?"), 0xFFFFFF))
        model.name?.let { v -> if (v != model.character?.name && v.isNotBlank()) lines.add(DetailLine(Component.translatable("vrmmod.vroidhub.variant", v), 0xCCCCFF)) }
        lines.add(DetailLine(Component.literal("by ${model.character?.user?.name ?: "?"}"), 0xAAAAAA))
        model.latest_character_model_version?.spec_version?.let { lines.add(DetailLine(Component.literal("VRM $it"), 0x888888)) }
        model.age_limit?.let { al ->
            when { al.is_r18 -> lines.add(DetailLine(Component.translatable("vrmmod.vroidhub.age_r18"), 0xFF4444))
                   al.is_r15 -> lines.add(DetailLine(Component.translatable("vrmmod.vroidhub.age_r15"), 0xFF8844)) }
        }
        if (!myModels.any { it.id == model.id } && !model.is_other_users_available) {
            lines.add(DetailLine(Component.translatable("vrmmod.vroidhub.not_available"), 0xFF4444))
        }
        val licenseItems = VRoidHubLicenseDisplay.buildItems(model)
        if (licenseItems.isNotEmpty()) {
            lines.add(DetailLine(Component.literal(""), 0))
            lines.add(DetailLine(Component.translatable("vrmmod.vroidhub.license.title"), 0xFFFF00))
            for (item in licenseItems) {
                val color = when (item.isOk) { true -> 0x66FF66; false -> 0xFF6666; null -> 0xCCCCCC }
                lines.add(DetailLine(item.label.copy().append(": ").append(item.value), color))
            }
        }

        val lineHeight = 10
        val visibleLines = (detailBottom - detailTop) / lineHeight
        detailTotalLines = lines.size; detailVisibleLines = visibleLines
        detailScrollOffset = detailScrollOffset.coerceIn(0, maxOf(0, lines.size - visibleLines))
        for (i in detailScrollOffset until minOf(lines.size, detailScrollOffset + visibleLines)) {
            val y = detailTop + (i - detailScrollOffset) * lineHeight
            if (lines[i].text.string.isNotEmpty()) guiGraphics.drawString(font, lines[i].text, detailX, y, lines[i].color)
        }
        if (detailScrollOffset > 0) guiGraphics.drawString(font, "▲", width - 15, detailTop, 0x888888)
        if (detailScrollOffset + visibleLines < lines.size) guiGraphics.drawString(font, "▼", width - 15, detailBottom - 10, 0x888888)
    }

    // ========================================================================
    // VRoid Hub helpers
    // ========================================================================

    private fun exchangeToken(code: String) {
        val session = authSession ?: return
        val config = vroidConfig
        val tokenDir = configDir.toPath()
        val gameDir = Minecraft.getInstance().gameDirectory.toPath()
        CompletableFuture.supplyAsync({
            VRoidHubAuth.exchangeToken(config, code, session).mapCatching {
                check(VRoidHubModelCache.deleteApiCache(gameDir)) { "Could not delete the model lists of the previous account" }
                VRoidHubAuth.saveToken(tokenDir, it)
            }
        }, Util.ioPool()).thenAccept { result ->
            Minecraft.getInstance().execute {
                result.onSuccess {
                    ModelSharing.onLoggedIn()
                    loadModels()
                }.onFailure { showError(it) }
            }
        }
    }

    private fun getAllDisplayModels(): List<CharacterModel> {
        val myIds = myModels.map { it.id }.toSet()
        val seen = mutableSetOf<String>(); val result = mutableListOf<CharacterModel>()
        for (model in myModels + heartModels) {
            if (model.id in seen) continue; seen.add(model.id)
            if (model.id !in myIds && !model.allowsAvatarUseByEveryone()) continue
            result.add(model)
        }
        return result
    }

    private fun buildModelLabel(model: CharacterModel): String {
        val charName = model.character?.name ?: "?"
        val variantName = model.name
        val name = if (variantName != null && variantName != charName && variantName.isNotBlank()) "$charName / $variantName" else charName
        val prefix = if (myModels.any { it.id == model.id }) "★ " else ""
        val age = when { model.age_limit?.is_r18 == true -> " [R18]"; model.age_limit?.is_r15 == true -> " [R15]"; else -> "" }
        return "$prefix$name$age"
    }

    /** Fetches the lists again, as the permissions may have changed since they were shown. */
    private fun onModelConfirmed(model: CharacterModel) = fetchModelLists(
        forceRefresh = true,
        onFailed = { e ->
            VrmMod.logger.warn("Failed to refresh the VRoid Hub model lists", e)
            resumeModelSelection(model, fetched = null)
        },
    ) { resumeModelSelection(model, it) }

    /** Uses [model], unless the user has left the list while waiting. [fetched] is null if the lists could not be fetched. */
    private fun resumeModelSelection(model: CharacterModel, fetched: ApiResponseCache?) {
        if (fetched != null) modelLists = fetched
        val refreshed = (myModels + heartModels).find { it.id == model.id } ?: model
        selectedModel = refreshed
        scrollOffset = scrollOffset.coerceIn(0, maxOf(0, getAllDisplayModels().size - 1))
        showVRoidHubState(VRoidHubState.LOGGED_IN)
        if (minecraft!!.screen === this && activeTab == Tab.VROID_HUB) judgeAndUseModel(refreshed, fetched)
    }

    /** Empty while the account is unknown. */
    private fun loadAccountId(): String = VRoidHubAuth.loadToken(configDir.toPath())?.accountId ?: ""

    private fun judgeAndUseModel(model: CharacterModel, fetched: ApiResponseCache?) {
        val accountId = loadAccountId()
        val (selection, needsAnswer) = judgeSelection(model.id, fetched, accountId)
        val canShare = VrmModConfig.load(configDir).shareOwnModel && hasMultiplayScope(vroidConfig.scope)
        if (!needsAnswer || !canShare) {
            useModel(selection, accountId)
            return
        }

        val confirmScreen = ConfirmScreen(
            { share ->
                minecraft!!.setScreen(this)
                useModel(selection.copy(shareable = share), accountId)
            },
            Component.translatable("vrmmod.sharing.confirm.title"),
            Component.translatable("vrmmod.sharing.confirm.message"),
            Component.translatable("vrmmod.sharing.confirm.share"),
            Component.translatable("vrmmod.sharing.confirm.private"),
        )
        minecraft!!.setScreen(confirmScreen)
        // The screen appears after a wait, so a key or click meant for something else must not press the button to share,
        // which gets the focus after keyboard input.
        confirmScreen.focused = null
        confirmScreen.setDelay(20)
    }

    /** The account may have changed since [selection] was judged for [accountId]. */
    private fun useModel(selection: VRoidHubSelection, accountId: String) {
        VrmModClient.applyConfig(VrmModConfig.load(configDir).withSelection(selection, judgedFor = accountId, accountId = loadAccountId()))
        ModelSharing.onReselected()
        OwnVRoidHubModel.load(Minecraft.getInstance().player?.uuid, redownload = true)
    }

    // ========================================================================
    // Navigation & input
    // ========================================================================

    override fun onClose() { minecraft?.setScreen(parent) }

    //? if HAS_NEW_VERTEX_API {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (activeTab == Tab.VROID_HUB && vroidHubState == VRoidHubState.LOGGED_IN) {
            if (mouseX < width / 2.0) {
                scrollOffset = (scrollOffset - scrollY.toInt()).coerceIn(0, maxOf(0, getAllDisplayModels().size - 1)); buildWidgets()
            } else {
                detailScrollOffset = (detailScrollOffset - scrollY.toInt()).coerceAtLeast(0)
            }
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }
    //?} else {
    /*override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (activeTab == Tab.VROID_HUB && vroidHubState == VRoidHubState.LOGGED_IN) {
            if (mouseX < width / 2.0) {
                scrollOffset = (scrollOffset - scrollY.toInt()).coerceIn(0, maxOf(0, getAllDisplayModels().size - 1)); buildWidgets()
            } else {
                detailScrollOffset = (detailScrollOffset - scrollY.toInt()).coerceAtLeast(0)
            }
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollY)
    }*/
    //?}
}
