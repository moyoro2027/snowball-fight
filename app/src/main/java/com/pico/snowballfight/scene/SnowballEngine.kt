package com.pico.snowballfight.scene

import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.snowballfight.game.BossRoster
import com.pico.snowballfight.game.GameSession
import com.pico.snowballfight.game.RunBuffs
import com.pico.snowballfight.game.ShopCatalog
import com.pico.snowballfight.game.SoundFx
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 场景与玩法运行时。
 *
 * 说明：这里用轻量自绘物理（重力 + 速度积分 + AABB 命中）驱动雪球与积木，
 * 不依赖物理引擎，便于在模拟器里稳定复现与调试。
 */
class SnowballEngine(private val session: GameSession) {

    private var content: SpatialViewContent? = null
    private var root: Entity? = null

    private val blocks = mutableListOf<BlockRuntime>()
    private val flying = mutableListOf<SnowballRuntime>()
    private val shopTargets = mutableListOf<ShopTarget>()
    private val snowflakes = mutableListOf<Snowflake>()
    private val layoutDeck = LayoutDeck(BlockLayouts.all.size)

    /** 分帧生成队列：装饰物逐帧建，避免启动时主线程被几百个实体卡死（真机会 ANR）。 */
    private val buildQueue = mutableListOf<() -> Unit>()

    private fun enqueueBuild(block: () -> Unit) {
        buildQueue.add(block)
    }

    private var glove: Entity? = null
    private var handBall: Entity? = null
    private var shopPanel: Entity? = null
    private var handGhost: Entity? = null
    private var shopCloseAt = 0L

    /** 手套上会被换色的部件（手掌 + 拇指），换装备时直接改材质。 */
    private val gloveParts = mutableListOf<Entity>()
    private var appliedGloveId = ""
    private var appliedCharmId = ""

    private var hudPanel: Entity? = null
    /** 主面板中心位置，射线指到面板、按住抓握键就能拖。 */
    private var handleX = -0.32f
    private var handleY = 1.5f
    /** 主面板拖动起点（只横向平移）。 */
    private var hudGrabStartX = 0f
    private var hudGrabPanelX = -0.32f
    private var holdStartAt = 0L
    private var stickMoveX = 0f
    private var stickMoveY = 0f
    private var hudOffsetX = 0f
    private var hudOffsetY = 0f
    private var gripDown = false
    private var sceneOffsetX = 0f
    private var sceneOffsetZ = 0f
    /** 场景朝向（度）：右摇杆转身用。 */
    /** 只有远景雪原的朝向：右摇杆转身时远景跟着转，桌子/积木/展板不动。 */
    private var panoYaw = 0f
    /** 右摇杆横向值。 */
    private var turnX = 0f

    /** 由 Compose 把主界面板交给引擎，摇杆能把提醒栏挪开挡视线的位置。 */
    fun attachHudPanel(entity: Entity?) {
        hudPanel = entity
    }

    /** 桌上右侧的金色方块：手势模式捏一下就能开关商店。 */
    private fun spawnShopBlock(sceneRoot: Entity) {
        val holder = Entity()
        holder.setName("shop_block")
        sceneRoot.addChild(holder)
        val base = ModelEntity(MeshResource.createBox(Vector3(0.17f, 0.05f, 0.17f), 0.01f), mat(woodColor))
        base.components[TransformComponent::class.java]
            ?.setPosition(Vector3(shopBlockPosition.x, tableTop + 0.025f, shopBlockPosition.z))
        holder.addChild(base)
        val cube = ModelEntity(MeshResource.createBox(Vector3(0.13f, 0.13f, 0.13f), 0.02f), mat(goldColor))
        cube.components[TransformComponent::class.java]?.apply {
            setPosition(shopBlockPosition)
            setEulerAngles(EulerAngles(0f, 45f, 0f))
        }
        holder.addChild(cube)
        val glint = ModelEntity(MeshResource.createSphere(0.035f), mat(Color4(1f, 0.98f, 0.82f, 1f)))
        glint.components[TransformComponent::class.java]
            ?.setPosition(Vector3(shopBlockPosition.x, shopBlockPosition.y + 0.1f, shopBlockPosition.z))
        holder.addChild(glint)
    }

    /** 右侧特效提示的过期时间，到点自动收起。 */
    private var fxUntilNanos = 0L

    private var handCharge = 0f
    private var grabbing = false
    private var handBallPosition: Vector3? = null

    // 手柄输入
    private var controllerPosition: Vector3? = null
    private var controllerForward: Vector3? = null
    private var controllerRotation: Quat? = null
    private var controllerAt = 0L
    private var triggerDown = false

    // 手势输入（PICO Space Pro 裸手）
    private var gesturePosition: Vector3? = null
    private var gestureForward: Vector3? = null
    private var gesturePinch = 0f
    private var gestureAt = 0L

    /** 最近 250ms 的手部位置采样，用来算抛出瞬间的手速。 */
    private val trail = ArrayDeque<Pair<Long, Vector3>>()
    private var activeForward = Vector3(0f, 0f, -1f)

    private var lastFrameNanos = 0L
    private var roundFirstHitAt = 0L
    private var roundCleared = false
    private var roundResetAt = 0L

    /** 藏在某块积木里的隐藏特效，命中后留到下一次攻击用掉。 */
    private var pendingPowerUp: PowerUp? = null

    /** 特效还能用几球：触发一次管 3 球。 */
    private var powerUpLeft = 0

    // 长按扳机搬动提醒栏
    private var triggerDownAt = 0L
    private var triggerStartPos: Vector3? = null
    private var hudDrag = false

    /** 积分倍率（双倍积分特效用）。 */
    private var scoreX = 1

    /** 每块积木 2.6 分，小数部分先攒着，避免被取整吃掉。 */
    private var scoreCarry = 0f

    /** 积木缩小特效的恢复时间点。 */
    private var shrinkRestoreAt = 0L

    /** 大手套特效的恢复时间点。 */
    private var bigGloveRestoreAt = 0L

    /** 手套常态缩放（跟 spawnGlove 里的 1.15 保持一致）。 */
    private val gloveBaseScale = 1.15f

    /** 雪球参数：外观缩放、判定半径、额外球数、扇形散开角度。 */
    private data class PowerSpec(
        val ballScale: Float,
        val hitRadius: Float,
        val extraBalls: Int,
        val spread: Float,
    )

    /** 隐藏特效种类：有增益也有减益，撞上哪种看运气。 */
    private enum class PowerUp(val label: String) {
        BigSnowball("雪球巨大化"),
        TinySnowball("雪球变迷你"),
        BigGlove("手套变大，一把三球"),
        ShrinkBlocks("积木缩小，一球多倒"),
        GiantBlocks("积木变大，更难推倒"),
        MultiShot("一球变五球"),
        DoubleScore("双倍积分"),
        WobblyShot("手滑，方向偏"),
    }

    /** 天气：每局随机换一种，影响飘雪方向和雪球的横向风偏。 */
    private enum class Weather(
        val label: String,
        val windX: Float,
        val fallSpeed: Float,
        val wall: Color4,
    ) {
        Clear("晴空雪原", 0.25f, 1f, Color4(0.88f, 0.93f, 1f, 1f)),
        Dusk("黄昏雪岭", 0.55f, 1f, Color4(0.97f, 0.76f, 0.60f, 1f)),
        Aurora("极光之夜", 0.35f, 0.85f, Color4(0.24f, 0.50f, 0.56f, 1f)),
        Blizzard("暴风雪", 2.6f, 3f, Color4(0.70f, 0.76f, 0.86f, 1f)),
    }

    private var weather = Weather.Clear
    private var weatherWalls = mutableListOf<Entity>()

    /** 每 50 局一个大循环，每 5 局来一只 BOSS，一共 10 种。 */
    private val bossHpTable = listOf(16, 20, 24, 28, 32, 36, 40, 44, 50, 60)

    /** BOSS 运行时：主体/头部/弱点三处判定球。 */
    private class BossRuntime(
        val root: Entity,
        val parts: List<Entity>,
        val bodyCenter: Vector3,
        val bodyRadius: Float,
        val headCenter: Vector3,
        val headRadius: Float,
        val weakCenter: Vector3,
        val weakRadius: Float,
    )

    private var boss: BossRuntime? = null
    private var bossHp = 0
    private var bossIndex = 0
    private var bossPopUntil = 0L

    /** BOSS 限时：到点还没打倒就算失败（15 秒起，逐只 +1 秒）。 */
    private var bossDeadline = 0L
    private var bossStartNanos = 0L

    /** 失败界面要先把手/扳机彻底松开，再重新按一次才算“手动重开”。 */
    private var failArmed = false

    /** 打完 BOSS 的三选一增益：选完才开下一局。 */
    private var buffPending = false

    /** BOSS 反击：往玩家身上扔的雪球。 */
    private val bossBalls = mutableListOf<BossBallRuntime>()
    private var nextBossAttackAt = 0L

    /** 金色光点的一层壳：跟着时间呼吸式放大缩小。 */
    private class GlowPart(val entity: Entity, val baseScale: Float)

    /** 秘密点：地图远处的小目标，砸中一个解锁一个，集齐 10 个发秘密神器。 */
    private class SecretPoint(
        val position: Vector3,
        val radius: Float,
        val holder: Entity?,
        val glowParts: List<GlowPart> = emptyList(),
    )

    private val secrets = mutableListOf<SecretPoint>()

    /** 命中隐藏点时的金色粒子，飘一下再消失。 */
    private class BurstParticle(
        val entity: Entity,
        var position: Vector3,
        val velocity: Vector3,
        var age: Float = 0f,
    )

    private val bursts = mutableListOf<BurstParticle>()

    /** BOSS 已经攻击过几次，用来做「每 N 次放个大招」的变化。 */
    private var bossAttackCounter = 0

    /** 挂在展板上的“隐藏神器进度”面板，每帧跟着场景一起动。 */
    private var secretPanel: Entity? = null

    /** 面板在场景里的相对位置：默认贴在左侧，射线指到面板按住抓握键就能挪。 */
    private var secretPanelLocal = Vector3(-1.72f, 1.55f, -1.29f)
    private var secretHoldStartAt = 0L
    private var secretDrag = false
    /** 手势模式：捏桌上的金色商店方块就能开关商店。 */
    private val shopBlockPosition = Vector3(1.02f, 1.17f, -2.23f)
    private var lastShopPinch = 0f
    private var shopSwipeX = 0f
    private var shopSwipeY = 0f
    /** 拖动起点：只按手的左右位移平移面板，面板留在原地不往脸上飞。 */
    private var secretGrabStartX = 0f
    private var secretGrabPanelX = -1.72f

    /** 远景雪原相对玩家的平移量（局部坐标），只有远景跟着走。 */
    private var panoLocalX = 0f
    private var panoLocalZ = 0f

    // Stage 的原点在用户脚下，眼高约 1.6m；台面和积木都按这个来摆。
    private val groundTop = 0f
    private val tableTop = 1.05f
    private val tableZ = -2.85f

    // 积木格子尺寸：5 列 × 0.34m = 1.7m，块头大、造型不铺满台面
    private val cellW = 0.34f
    private val cellH = 0.32f
    private val cellD = 0.32f

    private val groundMaterial = UnlitMaterial.create().apply {
        setBaseColor(Color4(0.93f, 0.95f, 0.99f, 1f))
    }
    private val tableMaterial = UnlitMaterial.create().apply {
        setBaseColor(Color4(0.34f, 0.40f, 0.52f, 1f))
    }
    private val tableTrimMaterial = UnlitMaterial.create().apply {
        setBaseColor(Color4(0.62f, 0.68f, 0.78f, 1f))
    }
    private val trimColor = Color4(0.62f, 0.68f, 0.78f, 1f)
    private val backdropMaterial = UnlitMaterial.create().apply {
        setBaseColor(Color4(0.80f, 0.88f, 0.98f, 1f))
    }
    private val sideMaterial = UnlitMaterial.create().apply {
        setBaseColor(Color4(0.90f, 0.94f, 1f, 1f))
    }

    // 雪景用色
    private val snowColor = Color4(0.98f, 0.99f, 1f, 1f)
    private val snowShadeColor = Color4(0.82f, 0.88f, 0.97f, 1f)
    private val coalColor = Color4(0.13f, 0.14f, 0.18f, 1f)
    private val carrotColor = Color4(1f, 0.55f, 0.15f, 1f)
    private val woodColor = Color4(0.42f, 0.28f, 0.18f, 1f)
    private val pineColor = Color4(0.10f, 0.38f, 0.24f, 1f)
    private val pineLightColor = Color4(0.16f, 0.50f, 0.32f, 1f)
    private val redColor = Color4(0.78f, 0.16f, 0.16f, 1f)
    private val goldColor = Color4(1f, 0.85f, 0.30f, 1f)
    private val skinColor = Color4(0.95f, 0.78f, 0.64f, 1f)
    private val mittenColor = Color4(0.86f, 0.20f, 0.24f, 1f)
    private val mittenTrimColor = Color4(0.97f, 0.95f, 0.90f, 1f)
    private val iceColor = Color4(0.72f, 0.88f, 0.97f, 1f)

    private val materialCache = mutableMapOf<Int, UnlitMaterial>()

    private fun mat(color: Color4): UnlitMaterial =
        materialCache.getOrPut(color.hashCode()) {
            // 缓存复用就必须转成全局资源，否则实体销毁时材质被释放，下一局再建模型就崩
            UnlitMaterial.create().apply { setBaseColor(color) }.also { it.toGlobal() }
        }

    /** 全景场景根：MR 模式整体隐藏。 */
    private var panoramaRoot: Entity? = null

    /** MR 模式下脚下的一小块雪地。 */
    private var mrSnowPatch: Entity? = null

    /** 桌上切换全景/MR 的小方块位置。 */
    private var modeSwitchPosition: Vector3? = null

    /** 把场景挂到 SpatialView 内容上；只执行一次。 */
    fun attach(content: SpatialViewContent) {
        if (this.content != null) return
        this.content = content
        val sceneRoot = Entity()
        sceneRoot.setName("snowball_root")
        content.addEntity(sceneRoot)
        root = sceneRoot

        val panorama = Entity()
        panorama.setName("panorama")
        sceneRoot.addChild(panorama)
        panoramaRoot = panorama

        buildTable(sceneRoot)
        spawnRound()
        spawnMrSnowPatch(sceneRoot)
        spawnGlove(sceneRoot)

        // 装饰物全部分帧生成：先给玩家一个马上能玩的台子
        enqueueBuild { buildPanorama(panorama) }
        enqueueBuild { spawnShopStands(sceneRoot) }
        spawnWinterScenery(panorama)
        enqueueBuild { spawnSnowfall(sceneRoot) }
        enqueueBuild { spawnSecrets(panorama) }

        // 还原上次选的模式，不弹提示
        panoramaRoot?.enabled = !session.mrMode
        mrSnowPatch?.enabled = session.mrMode
    }

    /** 切换 MR：只留飘雪、积木和脚下的一小块雪地，其余全景全部收起。 */
    fun setMrMode(enabled: Boolean) {
        session.setMrModeFlag(enabled)
        panoramaRoot?.enabled = !enabled
        mrSnowPatch?.enabled = enabled
        session.toast = if (enabled) "切到 MR：只剩飘雪和积木" else "回到雪原全景"
    }

    /** 桌上那个小方块的命中点：砸一下就能在 MR / 全景之间来回切。 */
    fun toggleMrMode() {
        setMrMode(!session.mrMode)
    }

    // ---------------------------------------------------------------- 场景

    /** 以玩家为圆心、0° 朝前的环形坐标。 */
    private fun ringPosition(radius: Float, angleDeg: Float): Pair<Float, Float> {
        val radians = angleDeg * PI.toFloat() / 180f
        return (radius * sin(radians)) to (-radius * cos(radians))
    }

    /** 环形全景：雪地 + 一圈雪坡 + 一圈远山，前后左右都有景。 */
    private fun buildPanorama(panorama: Entity) {
        // 雪地稍微抬高一点，避免和真实地板抢同一个平面出现闪烁/黑块
        val ground = ModelEntity(MeshResource.createBox(Vector3(60f, 0.1f, 60f), 0f), groundMaterial)
        ground.components[TransformComponent::class.java]?.setPosition(Vector3(0f, -0.03f, 0f))
        panorama.addChild(ground)

        // 四面高墙 + 顶棚：把真实居家环境整个挡住，视野里只剩雪原
        val wallColor = Color4(0.88f, 0.93f, 1f, 1f)
        val wallHeight = 22f
        listOf(
            Pair(Vector3(60f, wallHeight, 0.3f), Vector3(0f, wallHeight / 2f, -29.8f)),
            Pair(Vector3(60f, wallHeight, 0.3f), Vector3(0f, wallHeight / 2f, 29.8f)),
            Pair(Vector3(0.3f, wallHeight, 60f), Vector3(-29.8f, wallHeight / 2f, 0f)),
            Pair(Vector3(0.3f, wallHeight, 60f), Vector3(29.8f, wallHeight / 2f, 0f)),
            Pair(Vector3(60f, 0.3f, 60f), Vector3(0f, wallHeight, 0f)),
        ).forEach { (size, position) ->
            val wall = ModelEntity(MeshResource.createBox(size, 0f), mat(wallColor))
            wall.components[TransformComponent::class.java]?.setPosition(position)
            panorama.addChild(wall)
            weatherWalls.add(wall)
        }

        // 中景雪坡：一圈缓坡把地平线垫起来
        for (index in 0 until 10) {
            val (x, z) = ringPosition(9.5f + (index % 2) * 1.2f, index * 36f)
            val radius = 4.2f + (index % 3) * 0.6f
            val hill = ModelEntity(MeshResource.createSphere(radius), mat(snowColor))
            hill.components[TransformComponent::class.java]?.apply {
                setPosition(Vector3(x, 0.3f - radius, z))
                setScaleVector(Vector3(1f, 0.28f, 1f))
            }
            panorama.addChild(hill)
        }

        // 远山：一圈白色锥体
        for (index in 0 until 10) {
            val (x, z) = ringPosition(17f, index * 36f + 10f)
            val height = 5.5f + (index % 4) * 1.4f
            val mountain = ModelEntity(MeshResource.createCone(height * 0.66f, height), mat(snowShadeColor))
            mountain.components[TransformComponent::class.java]
                ?.setPosition(Vector3(x, height / 2f - 0.6f, z))
            panorama.addChild(mountain)
        }
        // 墙建好后按当前天气上色
        applyWeather()
    }

    /** 天气上色：把四周的雪原天幕染成当前天气的色。 */
    private fun applyWeather() {
        val wallMaterial = mat(weather.wall)
        weatherWalls.forEach { wall ->
            wall.components[ModelComponent::class.java]?.materials?.set(0, wallMaterial)
        }
    }

    /** 每局换一种天气，不连着重复。 */
    private fun rollWeather() {
        val options = Weather.values().filter { it != weather }
        weather = options[Random.nextInt(options.size)]
        session.weatherName = weather.label
        applyWeather()
    }

    /** MR 模式脚下的一小块雪地，方便看清团雪球的范围。 */
    private fun spawnMrSnowPatch(sceneRoot: Entity) {
        val patch = Entity()
        patch.setName("mr_snow_patch")
        sceneRoot.addChild(patch)
        addModel(
            patch,
            MeshResource.createBox(Vector3(3.6f, 0.06f, 3.0f), 0.02f),
            Color4(0.95f, 0.97f, 1f, 1f),
            Vector3(0f, 0.02f, -1.6f),
        )
        // 台子前后各一小堆雪，别让桌子悬空
        listOf(-1.5f, 1.5f).forEach { dx ->
            val mound = ModelEntity(MeshResource.createSphere(0.8f), mat(snowColor))
            mound.components[TransformComponent::class.java]?.apply {
                setPosition(Vector3(dx, 0.02f, -2.6f))
                setScaleVector(Vector3(1f, 0.12f, 1f))
            }
            patch.addChild(mound)
        }
        patch.enabled = false
        mrSnowPatch = patch
    }

    /** 桌子右端的小方块：砸中一次就在全景和 MR 之间切换。 */
    private fun spawnModeSwitch(sceneRoot: Entity) {
        val position = Vector3(1.16f, tableTop + 0.18f, tableZ + 0.12f)
        val holder = Entity()
        holder.setName("mode_switch")
        sceneRoot.addChild(holder)
        // 小立柱 + 雪托
        addModel(
            holder,
            MeshResource.createBox(Vector3(0.12f, 0.26f, 0.12f), 0.01f),
            woodColor,
            Vector3(position.x, tableTop + 0.13f, position.z),
        )
        addModel(
            holder,
            MeshResource.createCylinder(0.15f, 0.02f),
            goldColor,
            Vector3(position.x, tableTop + 0.02f, position.z),
        )
        // 冰块本体，一眼能看出是可以砸的
        addModel(
            holder,
            MeshResource.createBox(Vector3(0.19f, 0.19f, 0.19f), 0.04f),
            iceColor,
            position,
        )
        addModel(holder, MeshResource.createSphere(0.05f), goldColor, Vector3(position.x, position.y + 0.14f, position.z))
        modeSwitchPosition = position
    }

    private fun buildTable(sceneRoot: Entity) {
        val tableTopEntity = ModelEntity(
            MeshResource.createBox(Vector3(2.4f, 0.1f, 0.94f), 0f),
            tableMaterial,
        )
        tableTopEntity.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, tableTop - 0.05f, tableZ))
        sceneRoot.addChild(tableTopEntity)

        // 台面压边，看起来更像张正经桌子
        val trim = ModelEntity(MeshResource.createBox(Vector3(2.5f, 0.04f, 1.0f), 0f), tableTrimMaterial)
        trim.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, tableTop - 0.11f, tableZ))
        sceneRoot.addChild(trim)

        listOf(-0.95f, 0.95f).forEach { x ->
            listOf(tableZ - 0.32f, tableZ + 0.32f).forEach { z ->
                val leg = ModelEntity(MeshResource.createBox(Vector3(0.1f, tableTop - 0.1f, 0.1f), 0f), tableMaterial)
                leg.components[TransformComponent::class.java]
                    ?.setPosition(Vector3(x, (tableTop - 0.1f) / 2f, z))
                sceneRoot.addChild(leg)
            }
        }

        // 台面上不再铺薄雪层：它和积木底面几乎共面，会在头显里闪成一团
    }

    /** 加一个几何体到父节点，返回实体。 */
    private fun addModel(
        parent: Entity,
        mesh: MeshResource,
        color: Color4,
        position: Vector3,
        rotation: EulerAngles? = null,
        scale: Vector3? = null,
    ): Entity {
        val entity = ModelEntity(mesh, mat(color))
        entity.components[TransformComponent::class.java]?.apply {
            setPosition(position)
            rotation?.let { setEulerAngles(it) }
            scale?.let { setScaleVector(it) }
        }
        parent.addChild(entity)
        return entity
    }

    /** 冬日全景布景：主圣诞树、圣诞老人、小木屋、雪人、礼物堆、栅栏、路灯、雪屋、驯鹿，四面都摆满。 */
    private fun spawnWinterScenery(panorama: Entity) {
        // 中景雪堆，绕一圈
        for (index in 0 until 6) {
            enqueueBuild {
                val (x, z) = ringPosition(5.4f + (index % 2) * 1.5f, index * 60f + 18f)
                val radius = 1.6f + (index % 3) * 0.5f
                val mound = ModelEntity(MeshResource.createSphere(radius), mat(snowColor))
                mound.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(x, 0.16f - radius, z))
                    setScaleVector(Vector3(1f, 0.3f, 1f))
                }
                panorama.addChild(mound)
            }
        }

        // 正后方的主圣诞树：参考图里那棵挂满彩球、树顶带星星的
        val (mainTreeX, mainTreeZ) = ringPosition(9.2f, 7f)
        enqueueBuild { buildTree(panorama, Vector3(mainTreeX, 0f, mainTreeZ), 1.9f) }

        // 圣诞老人托着礼物站在树的右前方，保证正对玩家能看见
        val santaPosition = ringVector(6.6f, 34f)
        enqueueBuild { buildSanta(panorama, santaPosition) }

        // 远处的小木屋：左右各一栋，朝着场地中心，稍微抬高一点免得被雪坡挡住
        for ((index, angle) in listOf(46f, 314f).withIndex()) {
            enqueueBuild {
                val (x, z) = ringPosition(8.3f, angle)
                val cabinScale = if (index % 2 == 0) 1.25f else 1.1f
                buildCabin(panorama, Vector3(x, 0.18f, z), cabinScale, -angle)
            }
        }

        // 松树绕一圈，前后都有（避开门、雪屋和礼物堆，别被别的道具切掉半截）
        listOf(34f, 104f, 140f, 205f, 268f, 336f).forEachIndexed { index, angle ->
            enqueueBuild {
                val (x, z) = ringPosition(8.6f + (index % 3) * 0.9f, angle)
                buildTree(panorama, Vector3(x, 0f, z), 1.05f + (index % 4) * 0.22f)
            }
        }

        // 左边近处的雪人放大、往前挪，不再挤在礼物堆里看不清形状
        enqueueBuild { buildSnowman(panorama, ringVector(4.3f, 320f), 1.2f) }
        // 右边再补一只小的，两边都有雪人
        enqueueBuild { buildSnowman(panorama, ringVector(5.6f, 58f), 0.88f) }
        enqueueBuild { buildIgloo(panorama, ringVector(8.4f, 164f)) }

        // 左侧再补几棵松树（避开木屋和展板正后方，别被挡掉半截）
        listOf(272f to 6.6f, 288f to 7.0f, 296f to 9.4f).forEach { (angle, radius) ->
            enqueueBuild {
                val (x, z) = ringPosition(radius, angle)
                buildTree(panorama, Vector3(x, 0f, z), 1.1f)
            }
        }

        // 右侧两棵树之间原本是空档：补三棵高低错开的松树，把右边树林连成一片
        listOf(64f to 9.2f, 78f to 10.1f, 90f to 9.6f).forEachIndexed { index, (angle, radius) ->
            enqueueBuild {
                val (x, z) = ringPosition(radius, angle)
                buildTree(panorama, Vector3(x, 0f, z), 1.0f + (index % 3) * 0.18f)
            }
        }
        // 树根之间再垫两个雪堆，接缝不再是一条水平线
        listOf(70f to 8.4f, 84f to 8.9f).forEach { (angle, radius) ->
            enqueueBuild {
                val (x, z) = ringPosition(radius, angle)
                val mound = ModelEntity(MeshResource.createSphere(1.1f), mat(snowColor))
                mound.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(x, -0.02f, z))
                    setScaleVector(Vector3(1.4f, 0.42f, 1.2f))
                }
                panorama.addChild(mound)
            }
        }

        // 近处一圈雪堆，脚边有起伏，地面不再是一整块平板
        listOf(248f, 286f, 318f, 34f, 72f, 108f).forEachIndexed { index, angle ->
            enqueueBuild {
                val (x, z) = ringPosition(3.1f + (index % 2) * 0.55f, angle)
                val radius = 0.7f + (index % 3) * 0.22f
                val drift = ModelEntity(MeshResource.createSphere(radius), mat(snowShadeColor))
                drift.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(x, 0.02f - radius, z))
                    setScaleVector(Vector3(1.5f, 0.28f, 1.1f))
                }
                panorama.addChild(drift)
            }
        }

        val fenceLeft = ringVector(4.3f, 306f)
        enqueueBuild { buildFence(panorama, fenceLeft.x, fenceLeft.z, 4) }
        val lampLeft = ringVector(4.0f, 316f)
        val lampRight = ringVector(4.0f, 44f)
        enqueueBuild { buildStreetLamp(panorama, lampLeft) }
        enqueueBuild { buildStreetLamp(panorama, lampRight) }

        // 雪地上成堆的礼物盒，带丝带和蝴蝶结
        val giftA = ringVector(4.9f, 330f)
        val giftB = ringVector(4.9f, 30f)
        enqueueBuild { buildGiftPile(panorama, giftA, 1f) }
        enqueueBuild { buildGiftPile(panorama, giftB, 0.92f) }

        // 天空里的大雪花和星点
        listOf(0f, 108f, 268f).forEachIndexed { index, angle ->
            enqueueBuild {
                val (x, z) = ringPosition(11.5f + (index % 2), angle)
                buildSkySnowflake(panorama, Vector3(x, 3.6f + (index % 4) * 0.9f, z), 0.7f + (index % 3) * 0.15f)
            }
        }

        enqueueBuild { spawnSkyStars(panorama) }
    }

    private fun ringVector(radius: Float, angleDeg: Float): Vector3 {
        val (x, z) = ringPosition(radius, angleDeg)
        return Vector3(x, 0f, z)
    }

    // ------------------------------------------------------- 秘密点 & 展板

    /**
     * 秘密点的候选位置：全部落在远处（离玩家 8.5m 以上）的树尖、屋顶、雪人和天空雪花上，
     * 太近的（雪堆、礼物堆、栅栏、路灯）已经剔除，必须抬头往远处砸才够得着。
     */
    private val secretSpots: List<Vector3> = run {
        fun p(radius: Float, angle: Float, y: Float): Vector3 {
            val (x, z) = ringPosition(radius, angle)
            return Vector3(x, y, z)
        }
        listOf(
            p(9.2f, 7f, 6.9f),      // 主圣诞树尖
            p(9.5f, 104f, 5.0f),    // 右后侧松树尖
            p(9.8f, 205f, 4.6f),    // 左后侧松树尖
            p(8.3f, 46f, 2.9f),     // 右木屋屋顶
            p(8.3f, 314f, 2.9f),    // 左木屋屋顶
            p(8.4f, 164f, 1.55f),   // 雪屋尖
            p(6.6f, 34f, 2.3f),     // 圣诞老人帽尖
            p(11.5f, 0f, 4.4f),     // 天空里的大雪花
            p(11.5f, 268f, 5.2f),   // 另一片天空雪花
            p(12.8f, 88f, 5.6f),    // 右远处松林尖
            p(13.4f, 150f, 7.2f),   // 高空雪花
            p(17f, 10f, 5.0f),      // 远山山尖
            p(15.5f, 190f, 6.2f),   // 对面远山尖
            p(10.6f, 340f, 4.2f),   // 左前远处松树尖
        )
    }

    /** 随机撒出还没解锁的秘密点：7 个带微光提示，其余完全隐藏。 */
    private fun spawnSecrets(sceneRoot: Entity) {
        secrets.forEach { it.holder?.destroy() }
        secrets.clear()
        val remaining = (10 - session.secretCount).coerceAtLeast(0)
        if (remaining == 0) return
        val spots = secretSpots.shuffled().take(remaining)
        spots.forEachIndexed { index, position ->
            val glow = index < 7
            val holder = Entity()
            holder.setName("secret_$index")
            sceneRoot.addChild(holder)
            val parts = mutableListOf<GlowPart>()
            if (glow) {
                // 金色光点：亮芯 + 两层光晕 + 四颗飞尘 + 一道光柱，远看也醒目
                addModel(holder, MeshResource.createSphere(0.03f), Color4(1f, 1f, 0.92f, 1f), position)
                parts += GlowPart(
                    addModel(holder, MeshResource.createSphere(0.058f), Color4(1f, 0.82f, 0.28f, 0.55f), position),
                    1f,
                )
                parts += GlowPart(
                    addModel(holder, MeshResource.createSphere(0.1f), Color4(1f, 0.62f, 0.1f, 0.22f), position),
                    1f,
                )
                // 四颗环绕的小飞尘，让光点看起来在“呼吸”
                listOf(
                    Vector3(0.085f, 0.03f, 0f),
                    Vector3(-0.085f, -0.02f, 0f),
                    Vector3(0f, 0.07f, 0.08f),
                    Vector3(0f, -0.05f, -0.08f),
                ).forEach { offset ->
                    parts += GlowPart(
                        addModel(
                            holder,
                            MeshResource.createSphere(0.014f),
                            Color4(1f, 0.9f, 0.5f, 0.85f),
                            position.plus(offset),
                        ),
                        1f,
                    )
                }
                // 竖直光柱：远处一眼能看到位置
                addModel(
                    holder,
                    MeshResource.createCylinder(0.009f, 0.5f),
                    Color4(1f, 0.78f, 0.22f, 0.28f),
                    Vector3(position.x, position.y + 0.3f, position.z),
                )
            }
            secrets.add(SecretPoint(position, 0.26f, holder, parts))
        }
    }

    /** 金色光点呼吸：光晕和飞尘缓慢涨缩，看着像在闪。 */
    private fun stepSecretGlow(now: Long) {
        val t = now / 1_000_000_000f
        val pulse = 1f + 0.22f * sin(t * 2.4f)
        for (secret in secrets) {
            for (part in secret.glowParts) {
                val transform = part.entity.components[TransformComponent::class.java] ?: continue
                val s = part.baseScale * pulse
                transform.setScaleVector(Vector3(s, s, s))
            }
        }
    }

    /** 秘密点挂在远景雪原下，判定时要带上雪原的旋转和平移。 */
    private fun secretWorld(local: Vector3): Vector3 {
        val yawRad = panoYaw * PI.toFloat() / 180f
        val c = cos(yawRad)
        val s = sin(yawRad)
        return Vector3(
            local.x * c + local.z * s + panoLocalX,
            local.y,
            -local.x * s + local.z * c + panoLocalZ,
        )
    }

    /** 砸中秘密点：销毁标记、点亮展板，集齐 10 个发秘密神器。 */
    private fun claimSecret(secret: SecretPoint) {
        secrets.remove(secret)
        secret.holder?.destroy()
        val found = session.registerSecretFound()
        spawnSecretBurst(secretWorld(secret.position))
        session.secretRewardIndex = found
        session.secretReward = true
        session.fxTitle = "发现秘密点"
        session.fxDetail = "第 $found/10 个秘密点被砸中！"
        fxUntilNanos = System.nanoTime() + 5_000_000_000L
        session.toast = "秘密点 $found/10"
        SoundFx.playPower()
        if (found >= 10) {
            session.equip("charm_secret")
            session.toast = "十个秘密点全解锁！神器「雪神的秘宝」已戴上"
            session.fxTitle = "秘宝到手"
            session.fxDetail = "全新神器「雪神的秘宝」已自动佩戴"
            SoundFx.playCheer()
        }
    }

    /** 砸中隐藏点：一圈金色碎光炸开，非常显眼。 */
    private fun spawnSecretBurst(at: Vector3) {
        repeat(14) {
            val direction = Vector3(
                Random.nextFloat() * 2f - 1f,
                Random.nextFloat() * 2f - 1f,
                Random.nextFloat() * 2f - 1f,
            ).normalize()
            val particle = ModelEntity(
                MeshResource.createSphere(0.055f),
                mat(Color4(1f, 0.85f, 0.32f, 1f)),
            )
            particle.components[TransformComponent::class.java]?.setPosition(at)
            root?.addChild(particle)
            bursts.add(BurstParticle(particle, at, direction.times(1.6f + Random.nextFloat() * 1.2f)))
        }
    }

    private fun stepBursts(dt: Float) {
        val iterator = bursts.iterator()
        while (iterator.hasNext()) {
            val particle = iterator.next()
            particle.age += dt
            particle.position = particle.position.plus(particle.velocity.times(dt))
            val scale = (1f - particle.age / 0.9f).coerceAtLeast(0.05f)
            particle.entity.components[TransformComponent::class.java]?.apply {
                setPosition(particle.position)
                setScaleVector(Vector3(scale, scale, scale))
            }
            if (particle.age > 0.9f) {
                particle.entity.destroy()
                iterator.remove()
            }
        }
    }

    /** 「隐藏神器进度」面板：射线指到面板、按住抓握键就能拖到不挡视线的位置。 */
    fun attachSecretPanel(entity: Entity?) {
        secretPanel = entity
    }

    private fun syncSecretPanel() {
        val p = secretPanelLocal
        val yawDeg = atan2(-p.x, -p.z) * 180f / PI.toFloat()
        secretPanel?.components?.get(TransformComponent::class.java)?.apply {
            setPosition(Vector3(p.x, p.y, p.z))
            setEulerAngles(EulerAngles(0f, yawDeg, 0f))
        }
    }

    /** 雪顶小木屋：木墙 + 斜屋顶 + 烟囱 + 暖黄窗户。 */
    private fun buildCabin(parent: Entity, base: Vector3, scale: Float, yaw: Float) {
        val wallColor = Color4(0.80f, 0.64f, 0.46f, 1f)
        val wallDarkColor = Color4(0.62f, 0.46f, 0.32f, 1f)
        val windowColor = Color4(1f, 0.85f, 0.45f, 1f)

        val w = 1.5f * scale
        val h = 0.9f * scale
        val d = 1.15f * scale

        // 墙
        addModel(parent, MeshResource.createBox(Vector3(w, h, d), 0.02f), wallColor, Vector3(base.x, h / 2f, base.z), EulerAngles(0f, yaw, 0f))
        // 木梁
        addModel(parent, MeshResource.createBox(Vector3(w * 1.02f, 0.06f * scale, d * 1.02f), 0f), wallDarkColor, Vector3(base.x, h * 0.55f, base.z), EulerAngles(0f, yaw, 0f))
        // 坡屋顶：两片斜板 + 屋脊
        addModel(
            parent,
            MeshResource.createBox(Vector3(w * 1.16f, 0.09f * scale, d * 0.78f), 0.01f),
            snowColor,
            Vector3(base.x, h + 0.19f * scale, base.z + d * 0.29f),
            EulerAngles(-26f, yaw, 0f),
        )
        addModel(
            parent,
            MeshResource.createBox(Vector3(w * 1.16f, 0.09f * scale, d * 0.78f), 0.01f),
            snowColor,
            Vector3(base.x, h + 0.19f * scale, base.z - d * 0.29f),
            EulerAngles(26f, yaw, 0f),
        )
        addModel(parent, MeshResource.createBox(Vector3(w * 1.18f, 0.10f * scale, 0.12f * scale), 0.01f), snowColor, Vector3(base.x, h + 0.34f * scale, base.z))
        // 山墙（三角形用两层小盒子近似）
        addModel(parent, MeshResource.createBox(Vector3(w * 0.75f, 0.16f * scale, d * 0.96f), 0f), wallColor, Vector3(base.x, h + 0.08f * scale, base.z))
        addModel(parent, MeshResource.createBox(Vector3(w * 0.42f, 0.14f * scale, d * 0.96f), 0f), wallColor, Vector3(base.x, h + 0.22f * scale, base.z))

        // 烟囱 + 雪帽
        val chimneyX = base.x - w * 0.3f
        addModel(parent, MeshResource.createBox(Vector3(0.18f * scale, 0.42f * scale, 0.18f * scale), 0.02f), wallDarkColor, Vector3(chimneyX, h + 0.36f * scale, base.z - d * 0.1f))
        addModel(parent, MeshResource.createBox(Vector3(0.24f * scale, 0.06f * scale, 0.24f * scale), 0f), snowColor, Vector3(chimneyX, h + 0.58f * scale, base.z - d * 0.1f))

        // 门 + 门框
        addModel(
            parent,
            MeshResource.createBox(Vector3(0.3f * scale, 0.5f * scale, 0.05f * scale), 0.01f),
            wallDarkColor,
            Vector3(base.x + w * 0.3f, 0.25f * scale, base.z + d * 0.5f + 0.03f),
        )
        // 两扇暖黄窗
        listOf(-0.32f, -0.02f).forEach { dx ->
            addModel(
                parent,
                MeshResource.createBox(Vector3(0.22f * scale, 0.22f * scale, 0.05f * scale), 0f),
                windowColor,
                Vector3(base.x + w * dx, 0.5f * scale, base.z + d * 0.5f + 0.03f),
            )
        }
        // 屋檐下的雪堆
        val drift = ModelEntity(MeshResource.createSphere(0.55f * scale), mat(snowColor))
        drift.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(base.x, 0.02f, base.z + d * 0.6f))
            setScaleVector(Vector3(1f, 0.18f, 1f))
        }
        parent.addChild(drift)

        // 屋檐冰锥
        listOf(-0.44f, -0.16f, 0.16f, 0.44f).forEach { offset ->
            addModel(
                parent,
                MeshResource.createCone(0.035f * scale, 0.16f * scale),
                iceColor,
                Vector3(base.x + offset * scale * 1.5f, h + 0.02f * scale, base.z + d * 0.6f),
                EulerAngles(180f, 0f, 0f),
            )
        }
        // 烟囱冒的雪烟
        listOf(0f, 1f, 2f).forEach { index ->
            addModel(
                parent,
                MeshResource.createSphere((0.1f + index * 0.03f) * scale),
                snowShadeColor,
                Vector3(chimneyX + 0.05f * index * scale, h + (0.64f + index * 0.2f) * scale, base.z - d * 0.1f),
            )
        }
    }

    /** 雪地上的礼物堆：一堆彩色盒子，各自系丝带和蝴蝶结。 */
    private fun buildGiftPile(parent: Entity, base: Vector3, scale: Float) {
        val boxColors = listOf(
            redColor,
            goldColor,
            iceColor,
            Color4(0.42f, 0.72f, 0.46f, 1f),
            Color4(0.86f, 0.46f, 0.74f, 1f),
        )
        val ribbonColor = Color4(0.99f, 0.97f, 0.92f, 1f)
        val spots = listOf(
            Triple(-0.34f, 0.02f, 0),
            Triple(0.02f, -0.14f, 1),
            Triple(0.30f, 0.08f, 2),
            Triple(-0.14f, 0.30f, 3),
            Triple(0.24f, 0.30f, 4),
        )
        spots.forEach { (dx, dz, index) ->
            val size = (0.30f - (index % 3) * 0.05f) * scale
            val height = (0.26f + (index % 2) * 0.10f) * scale
            val x = base.x + dx * scale
            val z = base.z + dz * scale
            val color = boxColors[index % boxColors.size]

            addModel(parent, MeshResource.createBox(Vector3(size, height, size), 0.01f), color, Vector3(x, height / 2f, z))
            // 十字丝带
            addModel(parent, MeshResource.createBox(Vector3(size * 0.16f, height * 1.02f, size * 1.04f), 0f), ribbonColor, Vector3(x, height / 2f, z))
            addModel(parent, MeshResource.createBox(Vector3(size * 1.04f, height * 1.02f, size * 0.16f), 0f), ribbonColor, Vector3(x, height / 2f, z))
            // 蝴蝶结
            addModel(parent, MeshResource.createSphere(size * 0.14f), ribbonColor, Vector3(x, height + size * 0.05f, z))
            addModel(
                parent,
                MeshResource.createBox(Vector3(size * 0.4f, size * 0.1f, size * 0.12f), 0f),
                color,
                Vector3(x, height + size * 0.1f, z),
                EulerAngles(0f, 0f, 28f),
            )
            addModel(
                parent,
                MeshResource.createBox(Vector3(size * 0.4f, size * 0.1f, size * 0.12f), 0f),
                color,
                Vector3(x, height + size * 0.1f, z),
                EulerAngles(0f, 0f, -28f),
            )
        }
    }

    /** 天空里的大雪花：三片交叉的薄板，正对玩家。 */
    private fun buildSkySnowflake(parent: Entity, center: Vector3, size: Float) {
        repeat(3) { index ->
            addModel(
                parent,
                MeshResource.createBox(Vector3(size, size * 0.07f, size * 0.07f), 0f),
                snowColor,
                center,
                EulerAngles(0f, 0f, index * 60f),
            )
        }
        addModel(parent, MeshResource.createSphere(size * 0.09f), snowColor, center)
        // 六个小分叉
        repeat(6) { index ->
            val angle = index * 60f
            val radians = angle * Math.PI.toFloat() / 180f
            val px = center.x + kotlin.math.cos(radians) * size * 0.36f
            val py = center.y + kotlin.math.sin(radians) * size * 0.36f
            addModel(
                parent,
                MeshResource.createBox(Vector3(size * 0.22f, size * 0.05f, size * 0.05f), 0f),
                snowColor,
                Vector3(px, py, center.z),
                EulerAngles(0f, 0f, angle + 30f),
            )
        }
    }

    /** 夜空里的小星点，绕一圈。 */
    private fun spawnSkyStars(parent: Entity) {
        repeat(14) {
            val angle = Random.nextFloat() * 360f
            val (x, z) = ringPosition(10f + Random.nextFloat() * 4f, angle)
            val star = addModel(
                parent,
                MeshResource.createSphere(0.02f + Random.nextFloat() * 0.014f),
                if (Random.nextFloat() > 0.72f) goldColor else snowColor,
                Vector3(x, 3.2f + Random.nextFloat() * 5.2f, z),
            )
            star.setName("sky_star")
        }
    }

    private fun buildSnowman(parent: Entity, base: Vector3, scale: Float) {
        // 底座：用稍暗的雪色，雪人不会糊成一团白
        val pad = ModelEntity(MeshResource.createSphere(0.44f * scale), mat(snowShadeColor))
        pad.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(base.x, 0.03f, base.z))
            setScaleVector(Vector3(1.1f, 0.16f, 1.1f))
        }
        parent.addChild(pad)

        // 三层身子：下两层用微暗的雪色做明暗分层，形状一眼能看出来
        addModel(parent, MeshResource.createSphere(0.37f * scale), snowShadeColor, Vector3(base.x, 0.34f * scale, base.z))
        addModel(parent, MeshResource.createSphere(0.24f * scale), snowColor, Vector3(base.x, 0.78f * scale, base.z))
        addModel(parent, MeshResource.createSphere(0.22f * scale), snowColor, Vector3(base.x, 1.12f * scale, base.z))

        // 眼睛、嘴、胡萝卜鼻子
        addModel(parent, MeshResource.createSphere(0.042f * scale), coalColor, Vector3(base.x - 0.08f * scale, 1.18f * scale, base.z + 0.17f * scale))
        addModel(parent, MeshResource.createSphere(0.042f * scale), coalColor, Vector3(base.x + 0.08f * scale, 1.18f * scale, base.z + 0.17f * scale))
        listOf(-0.07f, 0f, 0.07f).forEach { dx ->
            addModel(parent, MeshResource.createSphere(0.022f * scale), coalColor, Vector3(base.x + dx * scale, 1.06f * scale, base.z + 0.185f * scale))
        }
        addModel(
            parent,
            MeshResource.createCone(0.05f * scale, 0.28f * scale),
            carrotColor,
            Vector3(base.x, 1.12f * scale, base.z + 0.3f * scale),
            EulerAngles(90f, 0f, 0f),
        )

        // 围巾：脖子一圈 + 垂下来的一段
        addModel(parent, MeshResource.createCylinder(0.2f * scale, 0.1f * scale), redColor, Vector3(base.x, 0.96f * scale, base.z))
        addModel(
            parent,
            MeshResource.createBox(Vector3(0.1f * scale, 0.34f * scale, 0.035f * scale), 0f),
            redColor,
            Vector3(base.x + 0.13f * scale, 0.82f * scale, base.z + 0.17f * scale),
            EulerAngles(0f, 0f, -12f),
        )

        // 纽扣
        listOf(0.66f, 0.78f, 0.9f).forEach { y ->
            addModel(parent, MeshResource.createSphere(0.035f * scale), coalColor, Vector3(base.x, y * scale, base.z + 0.21f * scale))
        }

        // 礼帽：帽檐 + 帽筒 + 帽子上的红边
        addModel(parent, MeshResource.createCylinder(0.27f * scale, 0.035f * scale), coalColor, Vector3(base.x, 1.28f * scale, base.z))
        addModel(parent, MeshResource.createCylinder(0.17f * scale, 0.22f * scale), coalColor, Vector3(base.x, 1.4f * scale, base.z))
        addModel(parent, MeshResource.createCylinder(0.173f * scale, 0.035f * scale), redColor, Vector3(base.x, 1.32f * scale, base.z))

        // 树枝胳膊：主枝 + 一根小分叉
        listOf(-1f, 1f).forEach { side ->
            addModel(
                parent,
                MeshResource.createBox(Vector3(0.56f * scale, 0.04f * scale, 0.04f * scale), 0f),
                woodColor,
                Vector3(base.x + side * 0.45f * scale, 0.92f * scale, base.z),
                EulerAngles(0f, 0f, -24f * side),
            )
            addModel(
                parent,
                MeshResource.createBox(Vector3(0.24f * scale, 0.03f * scale, 0.03f * scale), 0f),
                woodColor,
                Vector3(base.x + side * 0.62f * scale, 1.0f * scale, base.z),
                EulerAngles(0f, 0f, -58f * side),
            )
        }
        // 脚边两只小雪球，增加层次
        addModel(parent, MeshResource.createSphere(0.16f * scale), snowColor, Vector3(base.x - 0.34f * scale, 0.1f * scale, base.z + 0.2f * scale))
        addModel(parent, MeshResource.createSphere(0.13f * scale), snowColor, Vector3(base.x + 0.36f * scale, 0.08f * scale, base.z - 0.12f * scale))
    }

    private fun buildSanta(parent: Entity, base: Vector3) {
        // 靴子 + 裤腿
        listOf(-0.11f, 0.11f).forEach { dx ->
            addModel(parent, MeshResource.createBox(Vector3(0.14f, 0.1f, 0.24f), 0.02f), coalColor, Vector3(base.x + dx, 0.05f, base.z + 0.04f))
            addModel(parent, MeshResource.createCylinder(0.07f, 0.22f), redColor, Vector3(base.x + dx, 0.2f, base.z))
        }
        // 大衣、腰带、金扣
        addModel(parent, MeshResource.createCylinder(0.26f, 0.56f), redColor, Vector3(base.x, 0.58f, base.z))
        addModel(parent, MeshResource.createCylinder(0.265f, 0.08f), coalColor, Vector3(base.x, 0.48f, base.z))
        addModel(parent, MeshResource.createBox(Vector3(0.1f, 0.09f, 0.03f), 0f), goldColor, Vector3(base.x, 0.48f, base.z + 0.26f))
        // 白毛边
        addModel(parent, MeshResource.createCylinder(0.265f, 0.05f), snowColor, Vector3(base.x, 0.28f, base.z))
        // 圆滚滚的肚子 + 前襟白毛边（参考图里那身红袍）
        addModel(parent, MeshResource.createSphere(0.25f), redColor, Vector3(base.x, 0.56f, base.z + 0.02f))
        addModel(parent, MeshResource.createBox(Vector3(0.06f, 0.5f, 0.03f), 0f), snowColor, Vector3(base.x, 0.58f, base.z + 0.25f))
        // 肩上的白毛边
        addModel(parent, MeshResource.createCylinder(0.22f, 0.05f), snowColor, Vector3(base.x, 0.86f, base.z))
        // 手臂 + 手套
        listOf(-1f, 1f).forEach { side ->
            addModel(
                parent,
                MeshResource.createBox(Vector3(0.13f, 0.36f, 0.13f), 0.02f),
                redColor,
                Vector3(base.x + side * 0.31f, 0.62f, base.z),
                EulerAngles(0f, 0f, -16f * side),
            )
            addModel(parent, MeshResource.createSphere(0.075f), snowColor, Vector3(base.x + side * 0.36f, 0.42f, base.z + 0.02f))
        }
        // 头、胡子、小胡子、眼睛、红鼻头
        addModel(parent, MeshResource.createSphere(0.16f), skinColor, Vector3(base.x, 1.0f, base.z))
        addModel(parent, MeshResource.createSphere(0.155f), snowColor, Vector3(base.x, 0.9f, base.z + 0.05f))
        addModel(parent, MeshResource.createSphere(0.06f), snowColor, Vector3(base.x - 0.05f, 0.98f, base.z + 0.14f))
        addModel(parent, MeshResource.createSphere(0.06f), snowColor, Vector3(base.x + 0.05f, 0.98f, base.z + 0.14f))
        addModel(parent, MeshResource.createSphere(0.02f), coalColor, Vector3(base.x - 0.06f, 1.05f, base.z + 0.14f))
        addModel(parent, MeshResource.createSphere(0.02f), coalColor, Vector3(base.x + 0.06f, 1.05f, base.z + 0.14f))
        addModel(parent, MeshResource.createSphere(0.035f), Color4(0.9f, 0.35f, 0.35f, 1f), Vector3(base.x, 1.0f, base.z + 0.16f))
        // 帽子 + 白边 + 绒球
        addModel(parent, MeshResource.createCone(0.17f, 0.36f), redColor, Vector3(base.x, 1.22f, base.z))
        addModel(parent, MeshResource.createCylinder(0.175f, 0.05f), snowColor, Vector3(base.x, 1.09f, base.z))
        addModel(parent, MeshResource.createSphere(0.055f), snowColor, Vector3(base.x + 0.03f, 1.4f, base.z))
        // 抬手托着一份礼物，跟参考图里一样
        addModel(parent, MeshResource.createBox(Vector3(0.2f, 0.18f, 0.2f), 0.01f), goldColor, Vector3(base.x + 0.42f, 0.58f, base.z + 0.04f))
        addModel(parent, MeshResource.createBox(Vector3(0.21f, 0.04f, 0.21f), 0f), redColor, Vector3(base.x + 0.42f, 0.58f, base.z + 0.04f))
        // 礼物袋
        addModel(parent, MeshResource.createSphere(0.19f), woodColor, Vector3(base.x - 0.46f, 0.24f, base.z - 0.04f))
        addModel(parent, MeshResource.createCylinder(0.06f, 0.1f), goldColor, Vector3(base.x - 0.46f, 0.4f, base.z - 0.04f))
    }

    private fun buildIgloo(parent: Entity, base: Vector3) {
        val dome = ModelEntity(MeshResource.createSphere(1.15f), mat(iceColor))
        dome.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(base.x, 0f, base.z))
            setScaleVector(Vector3(1f, 0.72f, 1f))
        }
        parent.addChild(dome)

        // 入口通道
        addModel(parent, MeshResource.createCylinder(0.34f, 0.7f), iceColor, Vector3(base.x, 0.34f, base.z + 1.05f), EulerAngles(90f, 0f, 0f))
        addModel(parent, MeshResource.createCylinder(0.34f, 0.05f), coalColor, Vector3(base.x, 0.34f, base.z + 1.4f), EulerAngles(90f, 0f, 0f))

        // 冰砖缝
        listOf(0.32f, 0.62f).forEach { y ->
            addModel(parent, MeshResource.createCylinder(1.12f - y, 0.015f), snowShadeColor, Vector3(base.x, y, base.z))
        }
    }

    private fun buildReindeer(parent: Entity, base: Vector3) {
        addModel(parent, MeshResource.createBox(Vector3(0.5f, 0.28f, 0.22f), 0.05f), woodColor, Vector3(base.x, 0.62f, base.z))
        addModel(parent, MeshResource.createBox(Vector3(0.18f, 0.2f, 0.18f), 0.04f), woodColor, Vector3(base.x + 0.32f, 0.82f, base.z))
        addModel(parent, MeshResource.createBox(Vector3(0.16f, 0.1f, 0.12f), 0.03f), woodColor, Vector3(base.x + 0.44f, 0.76f, base.z))
        addModel(parent, MeshResource.createSphere(0.035f), Color4(0.9f, 0.2f, 0.2f, 1f), Vector3(base.x + 0.5f, 0.8f, base.z))
        // 四条腿
        listOf(-0.18f, 0.18f).forEach { dx ->
            listOf(-0.07f, 0.07f).forEach { dz ->
                addModel(parent, MeshResource.createCylinder(0.032f, 0.5f), woodColor, Vector3(base.x + dx, 0.25f, base.z + dz))
            }
        }
        // 鹿角
        listOf(-1f, 1f).forEach { side ->
            addModel(
                parent,
                MeshResource.createBox(Vector3(0.03f, 0.24f, 0.03f), 0f),
                Color4(0.62f, 0.5f, 0.32f, 1f),
                Vector3(base.x + 0.32f, 1.02f, base.z + side * 0.05f),
                EulerAngles(0f, 0f, -18f * side),
            )
            addModel(
                parent,
                MeshResource.createBox(Vector3(0.03f, 0.16f, 0.03f), 0f),
                Color4(0.62f, 0.5f, 0.32f, 1f),
                Vector3(base.x + 0.26f, 1.12f, base.z + side * 0.1f),
                EulerAngles(0f, 0f, 40f * side),
            )
        }
        // 尾巴 + 雪地
        addModel(parent, MeshResource.createSphere(0.055f), snowColor, Vector3(base.x - 0.28f, 0.7f, base.z))
    }

    private fun buildTree(parent: Entity, base: Vector3, scale: Float) {
        // 树干加粗加长，和第一层树冠接上，不再出现「树浮在空中」的空档
        addModel(parent, MeshResource.createCylinder(0.12f * scale, 0.7f * scale), woodColor, Vector3(base.x, 0.3f * scale, base.z))
        // 四层树冠，深绿与浅绿交替
        val layers = listOf(
            Triple(0.78f, 1.05f, 0.7f),
            Triple(0.6f, 1.0f, 1.15f),
            Triple(0.45f, 0.9f, 1.55f),
            Triple(0.3f, 0.75f, 1.9f),
        )
        layers.forEachIndexed { index, (radius, height, y) ->
            addModel(
                parent,
                MeshResource.createCone(radius * scale, height * scale),
                if (index % 2 == 0) pineColor else pineLightColor,
                Vector3(base.x, y * scale, base.z),
            )
            // 每层顶上的雪帽
            addModel(
                parent,
                MeshResource.createCone(radius * 0.72f * scale, height * 0.3f * scale),
                snowColor,
                Vector3(base.x, (y + height * 0.34f) * scale, base.z),
            )
        }
        // 树顶星星 + 挂饰
        addModel(parent, MeshResource.createSphere(0.085f * scale), goldColor, Vector3(base.x, 2.4f * scale, base.z))
        addModel(parent, MeshResource.createSphere(0.05f * scale), redColor, Vector3(base.x - 0.32f * scale, 1.02f * scale, base.z + 0.28f * scale))
        addModel(parent, MeshResource.createSphere(0.05f * scale), goldColor, Vector3(base.x + 0.26f * scale, 1.42f * scale, base.z + 0.22f * scale))
        // 树上挂的糖果棒：白杆 + 红白条纹
        listOf(0.3f).forEachIndexed { index, dx ->
            val caneY = (0.92f + index * 0.42f) * scale
            val caneX = base.x + dx * scale
            val caneZ = base.z + 0.34f * scale
            addModel(parent, MeshResource.createCylinder(0.032f * scale, 0.3f * scale), snowColor, Vector3(caneX, caneY, caneZ))
            addModel(parent, MeshResource.createCylinder(0.034f * scale, 0.05f * scale), redColor, Vector3(caneX, caneY + 0.08f * scale, caneZ))
        }
        // 树根雪堆
        val snowPad = ModelEntity(MeshResource.createSphere(0.5f * scale), mat(snowColor))
        snowPad.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(base.x, 0.02f, base.z))
            setScaleVector(Vector3(1f, 0.14f, 1f))
        }
        parent.addChild(snowPad)
    }

    private fun buildFence(parent: Entity, centerX: Float, z: Float, posts: Int) {
        for (index in 0 until posts) {
            val x = centerX + (index - (posts - 1) / 2f) * 0.46f
            addModel(parent, MeshResource.createBox(Vector3(0.07f, 0.62f, 0.07f), 0.01f), woodColor, Vector3(x, 0.31f, z))
            addModel(parent, MeshResource.createSphere(0.045f), snowColor, Vector3(x, 0.64f, z))
        }
        // 两道横档
        val width = posts * 0.46f
        listOf(0.22f, 0.46f).forEach { y ->
            addModel(parent, MeshResource.createBox(Vector3(width, 0.05f, 0.05f), 0f), woodColor, Vector3(centerX, y, z))
        }
    }

    private fun buildStreetLamp(parent: Entity, base: Vector3) {
        addModel(parent, MeshResource.createCylinder(0.05f, 1.75f), coalColor, Vector3(base.x, 0.87f, base.z))
        addModel(parent, MeshResource.createCylinder(0.16f, 0.06f), coalColor, Vector3(base.x, 0.03f, base.z))
        addModel(parent, MeshResource.createBox(Vector3(0.04f, 0.04f, 0.26f), 0f), coalColor, Vector3(base.x, 1.75f, base.z + 0.1f))
        addModel(parent, MeshResource.createBox(Vector3(0.02f, 0.16f, 0.02f), 0f), coalColor, Vector3(base.x, 1.66f, base.z + 0.22f))
        // 灯笼
        addModel(parent, MeshResource.createBox(Vector3(0.15f, 0.2f, 0.15f), 0.02f), goldColor, Vector3(base.x, 1.52f, base.z + 0.22f))
        addModel(parent, MeshResource.createCone(0.13f, 0.1f), coalColor, Vector3(base.x, 1.66f, base.z + 0.22f))
    }

    /** 飘雪：一小批雪花循环下落。 */
    private fun spawnSnowfall(sceneRoot: Entity) {
        // 同一份网格复用，70 片雪共用一份网格，雪花更密更明显又不拖慢主线程
        val flakeMesh = MeshResource.createSphere(0.028f)
        repeat(70) {
            val position = Vector3(
                Random.nextFloat() * 22f - 11f,
                Random.nextFloat() * 7f + 0.6f,
                -Random.nextFloat() * 13f + 0.5f,
            )
            val flake = ModelEntity(flakeMesh, mat(snowColor))
            val size = 0.7f + Random.nextFloat() * 1.3f
            flake.components[TransformComponent::class.java]?.apply {
                setPosition(position)
                setScaleVector(Vector3(size, size, size))
            }
            sceneRoot.addChild(flake)
            snowflakes.add(Snowflake(flake, position, 0.4f + Random.nextFloat() * 0.9f))
        }
    }

    /** 手上的棉手套，跟着手柄位姿走；换手套皮肤时整只换色。 */
    private fun spawnGlove(sceneRoot: Entity) {
        val entity = Entity()
        entity.setName("glove")
        sceneRoot.addChild(entity)
        gloveParts.clear()
        gloveParts.add(
            addModel(
                entity,
                MeshResource.createBox(Vector3(0.085f, 0.095f, 0.05f), 0.018f),
                mittenColor,
                Vector3(0f, 0f, -0.09f),
            ),
        )
        gloveParts.add(
            addModel(
                entity,
                MeshResource.createBox(Vector3(0.038f, 0.078f, 0.04f), 0.014f),
                mittenColor,
                Vector3(0.055f, 0.008f, -0.075f),
                EulerAngles(0f, 0f, -18f),
            ),
        )
        addModel(
            entity,
            MeshResource.createCylinder(0.046f, 0.07f),
            mittenTrimColor,
            Vector3(0f, -0.02f, -0.02f),
            EulerAngles(90f, 0f, 0f),
        )
        // 手腕，避免只有一截手掌飘在空中
        addModel(
            entity,
            MeshResource.createBox(Vector3(0.07f, 0.08f, 0.1f), 0.02f),
            mittenTrimColor,
            Vector3(0f, -0.01f, 0.06f),
        )
        entity.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(0f, 1.2f, -0.5f))
            // 手柄模式下手套要够大，才跟手柄比例协调
            setScaleVector(Vector3(1.15f, 1.15f, 1.15f))
        }
        // 没拿到追踪位姿之前不显示，免得凭空飘一只手
        entity.enabled = false
        glove = entity
        applyGloveScale()

        // 手势模式下的手掌：掌心 + 四指 + 拇指，跟着手走
        val ghost = Entity()
        ghost.setName("hand")
        sceneRoot.addChild(ghost)
        val handColor = Color4(0.96f, 0.80f, 0.66f, 1f)
        addModel(
            ghost,
            MeshResource.createBox(Vector3(0.072f, 0.022f, 0.085f), 0.012f),
            handColor,
            Vector3(0f, 0f, -0.03f),
        )
        listOf(-0.026f, -0.009f, 0.009f, 0.026f).forEachIndexed { index, dx ->
            val length = if (index == 0 || index == 3) 0.038f else 0.048f
            addModel(
                ghost,
                MeshResource.createBox(Vector3(0.013f, 0.018f, length), 0.006f),
                handColor,
                Vector3(dx, 0f, -0.072f - length / 2f),
            )
        }
        addModel(
            ghost,
            MeshResource.createBox(Vector3(0.014f, 0.018f, 0.04f), 0.006f),
            handColor,
            Vector3(-0.045f, 0f, -0.045f),
            EulerAngles(0f, 28f, 0f),
        )
        ghost.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, 1.2f, -0.5f))
        ghost.enabled = false
        sceneRoot.addChild(ghost)
        handGhost = ghost
    }

    // ---------------------------------------------------------------- 商店

    /** 装备摊位：左右各三根柱子，离玩家远一点，雪球砸中就能兑换。 */
    private fun spawnShopStands(sceneRoot: Entity) {
        // 摊位就摆在桌子两侧，抬手就能够到，不用满场找
        val stands = listOf(
            Triple("snow_ice", false, -1.35f to -2.15f),
            Triple("snow_rainbow", false, -1.75f to -2.55f),
            Triple("snow_star", false, -2.15f to -2.95f),
            Triple("glove_fleece", true, 1.35f to -2.15f),
            Triple("glove_iron", true, 1.75f to -2.55f),
            Triple("glove_bear", true, 2.15f to -2.95f),
        )

        stands.forEach { (id, isGlove, xz) ->
            val (x, z) = xz
            // 柱子 + 底座 + 顶上的雪
            val post = ModelEntity(MeshResource.createBox(Vector3(0.09f, 1.28f, 0.09f), 0.01f), tableMaterial)
            post.components[TransformComponent::class.java]?.setPosition(Vector3(x, 0.64f, z))
            sceneRoot.addChild(post)

            val foot = ModelEntity(MeshResource.createCylinder(0.26f, 0.08f), mat(trimColor))
            foot.components[TransformComponent::class.java]?.setPosition(Vector3(x, 0.04f, z))
            sceneRoot.addChild(foot)

            val cap = ModelEntity(MeshResource.createSphere(0.11f), mat(snowColor))
            cap.components[TransformComponent::class.java]?.setPosition(Vector3(x, 1.3f, z))
            sceneRoot.addChild(cap)

            // 货架小托盘
            val tray = ModelEntity(MeshResource.createBox(Vector3(0.28f, 0.03f, 0.24f), 0f), mat(trimColor))
            tray.components[TransformComponent::class.java]?.setPosition(Vector3(x, 1.07f, z))
            sceneRoot.addChild(tray)

            // 商品
            val itemColor = if (isGlove) gloveColor(id) else ShopCatalog.snowball(id).color
            val mesh = if (isGlove) {
                MeshResource.createBox(Vector3(0.19f, 0.15f, 0.16f), 0.02f)
            } else {
                MeshResource.createSphere(0.11f)
            }
            val item = ModelEntity(mesh, mat(itemColor))
            val itemPosition = Vector3(x, 1.24f, z)
            item.components[TransformComponent::class.java]?.setPosition(itemPosition)
            sceneRoot.addChild(item)

            // 商品描个金边，远处也看得见
            val ring = ModelEntity(MeshResource.createCylinder(0.17f, 0.02f), mat(goldColor))
            ring.components[TransformComponent::class.java]?.setPosition(Vector3(x, 1.11f, z))
            sceneRoot.addChild(ring)

            shopTargets.add(ShopTarget(id, item, itemPosition, Vector3(0.19f, 0.17f, 0.19f)))
        }

        // 后方的“装备铺”招牌
        val boardZ = -5.6f
        val board = ModelEntity(MeshResource.createBox(Vector3(2.2f, 0.7f, 0.08f), 0.02f), mat(woodColor))
        board.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, 1.6f, boardZ))
        sceneRoot.addChild(board)

        val boardTrim = ModelEntity(MeshResource.createBox(Vector3(2.3f, 0.8f, 0.05f), 0f), mat(goldColor))
        boardTrim.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, 1.6f, boardZ - 0.03f))
        sceneRoot.addChild(boardTrim)

        // 招牌上的三颗“商品”图标
        listOf(-0.65f, 0f, 0.65f).forEachIndexed { index, dx ->
            val icon = ModelEntity(MeshResource.createSphere(0.13f), mat(if (index == 1) goldColor else snowColor))
            icon.components[TransformComponent::class.java]
                ?.setPosition(Vector3(dx, 1.6f, boardZ + 0.08f))
            sceneRoot.addChild(icon)
        }

        listOf(-1.4f, 1.4f).forEach { dx ->
            val pole = ModelEntity(MeshResource.createBox(Vector3(0.09f, 1.6f, 0.09f), 0f), mat(woodColor))
            pole.components[TransformComponent::class.java]
                ?.setPosition(Vector3(dx, 0.8f, boardZ))
            sceneRoot.addChild(pole)
        }

        // 招牌上的积雪
        val snowCap = ModelEntity(MeshResource.createBox(Vector3(2.24f, 0.06f, 0.12f), 0f), mat(snowColor))
        snowCap.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, 1.98f, boardZ))
        sceneRoot.addChild(snowCap)
    }

    private fun gloveColor(id: String): Color4 = when (id) {
        "glove_fleece" -> Color4(0.95f, 0.62f, 0.30f, 1f)
        "glove_iron" -> Color4(0.55f, 0.58f, 0.66f, 1f)
        "glove_bear" -> Color4(0.45f, 0.30f, 0.20f, 1f)
        else -> mittenColor
    }

    /** 砸中摊位：把商店界面拉出来，同时买下或换上。 */
    private fun handleShopHit(target: ShopTarget) {
        val now = System.nanoTime()
        if (now - target.lastHitAt < 600_000_000L) return
        target.lastHitAt = now
        openShop(target.id)
        SoundFx.playBuy()
        val owns = session.owns(target.id)
        if (owns) {
            session.equip(target.id)
            session.toast = "换上了，试试手感"
        } else {
            session.purchase(target.id)
        }
    }

    private fun openShop(id: String) {
        session.shopHighlight = id
        shopPanel?.enabled = true
        shopVisible = true
        session.shopOpen = true
        shopCloseAt = System.nanoTime() + 12_000_000_000L
        val ids = shopIds()
        val at = ids.indexOf(id)
        if (at >= 0) shopIndex = at
        shopSwipeX = gesturePosition?.x ?: 0f
        shopSwipeY = gesturePosition?.y ?: 0f
        lastShopPinch = gesturePinch
    }

    private fun closeShop() {
        session.shopOpen = false
        shopVisible = false
        shopPanel?.enabled = false
    }

    private fun shopIds(): List<String> =
        ShopCatalog.snowballs.map { it.id } + ShopCatalog.gloves.map { it.id } + ShopCatalog.charms.map { it.id }

    /** 按格子移动商店选择：dr 行、dc 列，空格子沿列找最近的有效商品。 */
    private fun moveShopSelection(dr: Int, dc: Int) {
        val ids = shopIds()
        if (ids.isEmpty()) return
        val current = shopGridPos(ids, shopIndex % ids.size)
        val next = nearestShopIndex(ids, (current.first + dr).coerceIn(0, 9), (current.second + dc).coerceIn(0, 1))
        if (next >= 0) shopIndex = next
        session.shopHighlight = ids[shopIndex % ids.size]
    }

    private fun confirmShopSelection() {
        val ids = shopIds()
        if (ids.isEmpty()) return
        val id = ids[shopIndex % ids.size]
        val target = shopTargets.firstOrNull { it.id == id }
        if (target != null) {
            handleShopHit(target)
        } else if (ShopCatalog.charm(id) != null) {
            handleCharmSelect(id)
        } else {
            selectShopItem(id)
        }
    }

    /** 手势模式逛商店：左右/上下挥手换格子，捏一下买；捏金色方块则收起商店。 */
    private fun handleGestureShop(handPos: Vector3, aimingBlock: Boolean) {
        if (gesturePinch > 0.8f && lastShopPinch <= 0.8f) {
            if (aimingBlock) closeShop() else confirmShopSelection()
        }
        if (gesturePinch < 0.4f) {
            val dx = handPos.x - shopSwipeX
            val dy = handPos.y - shopSwipeY
            if (abs(dx) > 0.13f) {
                moveShopSelection(0, if (dx > 0f) 1 else -1)
                shopSwipeX = handPos.x
            }
            if (abs(dy) > 0.13f) {
                moveShopSelection(if (dy > 0f) -1 else 1, 0)
                shopSwipeY = handPos.y
            }
        }
        lastShopPinch = gesturePinch
    }

    /** 商店页里的神器：没买过就买，买过就戴上/摘下。 */
    private fun handleCharmSelect(id: String) {
        openShop(id)
        SoundFx.playBuy()
        val charm = ShopCatalog.charm(id) ?: return
        if (charm.secret && !session.owns(id)) {
            session.toast = "秘密神器：集齐 10 个秘密点才能解锁"
            return
        }
        if (session.owns(id)) {
            session.equip(id)
            session.toast = if (session.ownedCharm == id) {
                "戴上了神器：${charm.name}"
            } else {
                "摘下了：${charm.name}"
            }
        } else {
            if (session.purchase(id)) {
                session.equip(id)
                session.toast = "买下并戴上了：${charm.name}"
            }
        }
    }

    /** 由 Compose 把商店面板实体交给引擎，用来做显示/隐藏。 */
    fun attachShopPanel(entity: Entity?) {
        shopPanel = entity
        entity?.enabled = false
    }

    // ------------------------------------------------------- 手柄按键（面板控件点不动，改走按键）

    private var lastAPressed = false
    private var lastBPressed = false
    private var lastStickPressed = false
    private var lastThumbX = 0f
    private var lastThumbY = 0f
    private var shopVisible = false
    private var shopIndex = 0

    /** B 开关装备铺；左摇杆移动/挑商品；右摇杆转身；A 买下或戴上；摇杆按下切全景/MR。 */
    fun setControllerButtons(
        a: Boolean,
        b: Boolean,
        stick: Boolean,
        thumbX: Float,
        thumbY: Float,
        grip: Boolean,
        turn: Float,
    ) {
        gripDown = grip
        turnX = turn
        // 失败界面：先松手，再重新按 A 才算手动重开，免得刚失败就被上一个动作带回去
        if (session.gameOver) {
            if (!a) failArmed = true
            if (a && !lastAPressed && failArmed) restartRun()
            lastAPressed = a
            lastBPressed = b
            lastStickPressed = stick
            lastThumbX = thumbX
            return
        }
        // 神器碎片提示页：按 A 关闭后继续
        if (session.secretReward) {
            if (a && !lastAPressed) session.secretReward = false
            lastAPressed = a
            lastBPressed = b
            lastStickPressed = stick
            lastThumbX = thumbX
            return
        }
        // 打败 BOSS 的恭喜页：玩家手动按 A 才继续
        if (session.bossVictory.isNotEmpty()) {
            if (a && !lastAPressed) {
                session.bossVictory = ""
                openBuffDraft()
            }
            lastAPressed = a
            lastBPressed = b
            lastStickPressed = stick
            lastThumbX = thumbX
            return
        }
        // 三选一增益：摇杆左右挑，A 确认
        if (buffPending) {
            val count = session.buffChoices.size
            if (count > 0) {
                if (thumbX > 0.6f && lastThumbX <= 0.6f) session.buffIndex = (session.buffIndex + 1) % count
                if (thumbX < -0.6f && lastThumbX >= -0.6f) session.buffIndex = (session.buffIndex - 1 + count) % count
                if (a && !lastAPressed) confirmBuff()
            }
            lastAPressed = a
            lastBPressed = b
            lastStickPressed = stick
            lastThumbX = thumbX
            return
        }
        if (b && !lastBPressed) {
            shopVisible = !shopVisible
            session.shopOpen = shopVisible
            shopPanel?.enabled = shopVisible
            session.toast = if (shopVisible) "装备铺：摇杆挑，A 买下/戴上，B 收起" else "收起了装备铺"
        }
        if (stick && !lastStickPressed && !shopVisible) setMrMode(!session.mrMode)

        // 不开商店时，左摇杆直接走位（不用按 Grip）
        if (shopVisible) {
            stickMoveX = 0f
            stickMoveY = 0f
        } else {
            stickMoveX = if (kotlin.math.abs(thumbX) > 0.15f) thumbX else 0f
            stickMoveY = if (kotlin.math.abs(thumbY) > 0.15f) thumbY else 0f
        }

        // 菜单里的商品 = 雪球一列 + 手套一列 + 神器两列，和商店页的摆法一致
        val ids = shopIds()
        if (ids.isNotEmpty() && shopVisible) {
            // 上下左右推摇杆，对应商店里的上下左右选格子
            if (lastThumbX < 0.6f && thumbX > 0.6f) moveShopSelection(0, 1)
            if (lastThumbX > -0.6f && thumbX < -0.6f) moveShopSelection(0, -1)
            if (lastThumbY < 0.6f && thumbY > 0.6f) moveShopSelection(-1, 0)
            if (lastThumbY > -0.6f && thumbY < -0.6f) moveShopSelection(1, 0)
            session.shopHighlight = ids[shopIndex % ids.size]
        }
        if (a && !lastAPressed && shopVisible && ids.isNotEmpty()) {
            confirmShopSelection()
        }

        lastAPressed = a
        lastBPressed = b
        lastStickPressed = stick
        lastThumbX = thumbX
        lastThumbY = thumbY
    }

    /** 商店格子坐标：雪球在第 0 列、手套在第 1 列，神器在下面两列排。 */
    private fun shopGridPos(ids: List<String>, index: Int): Pair<Int, Int> {
        val i = index % ids.size
        val snowCount = ShopCatalog.snowballs.size
        val gloveCount = ShopCatalog.gloves.size
        return when {
            i < snowCount -> i to 0
            i < snowCount + gloveCount -> (i - snowCount) to 1
            else -> {
                val j = i - snowCount - gloveCount
                (snowCount + j / 2) to (j % 2)
            }
        }
    }

    /** 找离目标格子最近的有效商品（该格子空着就沿这一列上下找）。 */
    private fun nearestShopIndex(ids: List<String>, row: Int, col: Int): Int {
        ids.indices.firstOrNull { val p = shopGridPos(ids, it); p.first == row && p.second == col }
            ?.let { return it }
        var r = row - 1
        while (r >= 0) {
            val hit = ids.indices.firstOrNull { val p = shopGridPos(ids, it); p.first == r && p.second == col }
            if (hit != null) return hit
            r--
        }
        r = row + 1
        while (r <= 9) {
            val hit = ids.indices.firstOrNull { val p = shopGridPos(ids, it); p.first == r && p.second == col }
            if (hit != null) return hit
            r++
        }
        return -1
    }

    /** 普通雪球/手套（不在摊位上也能直接买或换）。 */
    private fun selectShopItem(id: String) {
        SoundFx.playBuy()
        if (session.owns(id)) {
            session.equip(id)
            session.toast = "换上了，试试手感"
        } else if (session.purchase(id)) {
            session.equip(id)
            session.toast = "买下并换上了"
        }
    }

    // ---------------------------------------------------------------- 输入

    /** 手柄位姿，每帧从追踪数据喂进来。 */
    fun updateControllerHand(position: Vector3?, rotation: Quat?) {
        controllerPosition = position
        controllerRotation = rotation
        controllerForward = rotation?.rotateVector(Vector3(0f, 0f, -1f))?.normalize()
        controllerAt = System.nanoTime()
    }

    /** 手柄扳机按下/松开。 */
    fun setTrigger(pressed: Boolean) {
        // 失败界面：先松扳机，再扣一次才算手动重开
        if (session.gameOver) {
            if (!pressed) failArmed = true
            if (pressed && !triggerDown && failArmed) restartRun()
            triggerDown = pressed
            return
        }
        // 神器碎片提示页：扣扳机 / 捏合关闭
        if (session.secretReward) {
            if (pressed && !triggerDown) session.secretReward = false
            triggerDown = pressed
            return
        }
        // 打败 BOSS 的恭喜页：扣扳机 / 捏合确认
        if (session.bossVictory.isNotEmpty()) {
            if (pressed && !triggerDown) {
                session.bossVictory = ""
                openBuffDraft()
            }
            triggerDown = pressed
            return
        }
        // 三选一增益：扣扳机确认
        if (buffPending) {
            if (pressed && !triggerDown) confirmBuff()
            triggerDown = pressed
            return
        }
        if (pressed && !triggerDown) {
            triggerDownAt = System.nanoTime()
            triggerStartPos = handBallPosition
            hudDrag = false
        }
        if (!pressed && triggerDown && hudDrag) {
            // 搬完面板松手：手里的雪团直接散掉，不算投掷
            hudDrag = false
            handBall?.destroy()
            handBall = null
            session.toast = "主面板放好了"
        }
        triggerDown = pressed
    }

    /**
     * 裸手输入：手掌位置、朝向、捏合力度（0~1）。
     * PINCH 过阈值算抓住，张开算松手投出去。
     */
    fun updateGesture(pos: Vector3?, forward: Vector3?, pinch: Float, ready: Boolean) {
        // 失败界面：先松手，再捏一下才算手动重开
        if (session.gameOver) {
            gesturePosition = null
            gesturePinch = 0f
            if (!ready || pinch < 0.5f) failArmed = true
            if (ready && pinch > 0.9f && failArmed) restartRun()
            return
        }
        // 三选一增益：捏一下确认
        if (buffPending) {
            gesturePosition = null
            gesturePinch = 0f
            if (ready && pinch > 0.9f) confirmBuff()
            return
        }
        gesturePosition = pos
        gestureForward = forward
        gesturePinch = if (ready) pinch else 0f
        gestureAt = System.nanoTime()
    }

    /** 换手套后立刻给手套部件换色，装备效果肉眼可见。 */
    private fun applyGloveSkin() {
        val id = session.ownedGlove
        if (id == appliedGloveId) return
        appliedGloveId = id
        val color = gloveColor(id)
        gloveParts.forEach { part ->
            part.components[ModelComponent::class.java]?.materials?.set(0, mat(color))
        }
    }

    /** 手套大小 = 常态 × 神器倍率 ×（大手套特效生效时的 2.5 倍）。 */
    private fun applyGloveScale() {
        val charmScale = session.currentCharm?.gloveScale ?: 1f
        val big = if (bigGloveRestoreAt != 0L) 2.5f else 1f
        val s = gloveBaseScale * charmScale * big
        glove?.components[TransformComponent::class.java]?.setScaleVector(Vector3(s, s, s))
    }

    /** 换神器后手套大小要跟着变，每帧比对一次就够了。 */
    private fun syncGloveScale() {
        val id = session.ownedCharm
        if (id == appliedCharmId) return
        appliedCharmId = id
        applyGloveScale()
    }

    /** 手柄/手朝前发射线，命中半径内就算「指到了」。 */
    private fun pointingAt(origin: Vector3, dir: Vector3, target: Vector3, radius: Float, maxDistance: Float): Boolean {
        val dx = target.x - origin.x
        val dy = target.y - origin.y
        val dz = target.z - origin.z
        val along = dx * dir.x + dy * dir.y + dz * dir.z
        if (along < 0f || along > maxDistance) return false
        val lenSq = dx * dx + dy * dy + dz * dz
        val perp = sqrt(max(0f, lenSq - along * along))
        return perp <= radius
    }

    /** 射线指到竖直面板（平面 z = center.z 的矩形范围）就算指到。 */
    private fun aimingPanel(origin: Vector3, dir: Vector3, center: Vector3, halfW: Float, halfH: Float, maxDistance: Float): Boolean {
        if (dir.z > -0.05f) return false
        val t = (center.z - origin.z) / dir.z
        if (t < 0.15f || t > maxDistance) return false
        val hitX = origin.x + dir.x * t
        val hitY = origin.y + dir.y * t
        return abs(hitX - center.x) <= halfW && abs(hitY - center.y) <= halfH
    }

    private fun stepInput(now: Long, dt: Float) {
        // 碎片提示页开着的时候停手，别边看边团雪球
        if (session.secretReward) return
        val handFresh = gesturePosition != null && now - gestureAt < 250_000_000L
        if (session.handReady != handFresh) session.handReady = handFresh
        val rawPosition = if (handFresh) gesturePosition else controllerPosition
        val forward = (if (handFresh) gestureForward else controllerForward) ?: Vector3(0f, 0f, -1f)
        activeForward = forward

        // 位姿贴着地面（模拟器/头显丢追踪时常见）就当成没追踪到，别让手套糊在脸上
        val scenePosition = rawPosition?.let { worldToScene(it) }?.takeIf { it.y > 0.6f }
        // 手套直接贴在手/手柄的位置上；雪球再往前挪一点，落在掌心
        val glovePos = scenePosition ?: Vector3(0f, 1.24f, -0.42f)
        val hold = glovePos.plus(forward.times(if (handFresh) 0.19f else 0.24f))
        handBallPosition = hold

        if (scenePosition != null) {
            applyGloveSkin()
            glove?.apply {
                // 手势模式戴棉手套很怪，改成显示手掌；手柄模式才显示手套
                enabled = !handFresh
                components[TransformComponent::class.java]?.apply {
                    // 手套贴在手柄/手的确切位置上，看起来才像自己戴着的
                    setPosition(glovePos)
                    if (!handFresh) controllerRotation?.let { setQuaternion(it) }
                }
            }
            // 手势模式不再显示任何手部模型，避免挡视线
            handGhost?.enabled = false
            trail.addLast(now to hold)
            while (trail.size > 16) trail.removeFirst()
            while (trail.isNotEmpty() && now - trail.first().first > 250_000_000L) trail.removeFirst()
        } else {
            glove?.enabled = false
            handGhost?.enabled = false
            trail.clear()
        }

        // 射线指到主面板，按住抓握键（手势模式长捏合）0.5 秒就能拖动
        val aimingHandle = aimingPanel(glovePos, forward, Vector3(handleX, handleY, -0.95f), 0.34f, 0.38f, 4.5f)
        val holding = if (handFresh) gesturePinch > 0.8f else gripDown
        if (holding && aimingHandle) {
            if (holdStartAt == 0L) holdStartAt = now
            if (!hudDrag && (now - holdStartAt) / 1_000_000_000f > 0.5f) {
                hudDrag = true
                hudGrabStartX = glovePos.x
                hudGrabPanelX = handleX
                session.toast = "正在移动主面板，左右拖，松开就放好"
            }
        } else if (!holding) {
            holdStartAt = 0L
            hudDrag = false
        }
        if (hudDrag) {
            // 面板留在原地，只按手的左右位移横向平移，阻尼跟随更顺滑
            val k = min(1f, dt * 14f)
            val targetX = (hudGrabPanelX + (glovePos.x - hudGrabStartX)).coerceIn(-1.5f, 1.4f)
            handleX += (targetX - handleX) * k
            hudPanel?.components?.get(TransformComponent::class.java)
                ?.setPosition(Vector3(handleX, handleY, -0.95f))
            grabbing = false
            handBall?.destroy()
            handBall = null
            return
        }

        // 隐藏神器面板同样：射线指到面板，按住抓握键 0.5 秒拖开
        val aimingSecretHandle = aimingPanel(glovePos, forward, secretPanelLocal, 0.24f, 0.22f, 6f)
        if (holding && aimingSecretHandle) {
            if (secretHoldStartAt == 0L) secretHoldStartAt = now
            if (!secretDrag && (now - secretHoldStartAt) / 1_000_000_000f > 0.5f) {
                secretDrag = true
                secretGrabStartX = glovePos.x
                secretGrabPanelX = secretPanelLocal.x
                session.toast = "正在移动神器进度面板，左右拖，松开就放好"
            }
        } else if (!holding) {
            secretHoldStartAt = 0L
            secretDrag = false
        }
        if (secretDrag) {
            // 神器面板同样留在原地，只按手左右移动；高度和远近都不变
            val k = min(1f, dt * 14f)
            val targetX = (secretGrabPanelX + (glovePos.x - secretGrabStartX)).coerceIn(-3.2f, 3.2f)
            secretPanelLocal = Vector3(
                secretPanelLocal.x + (targetX - secretPanelLocal.x) * k,
                secretPanelLocal.y,
                secretPanelLocal.z,
            )
            grabbing = false
            handBall?.destroy()
            handBall = null
            return
        }

        // 捏合带一点回差，免得抖一下就断续
        val intent = if (handFresh) {
            if (grabbing) gesturePinch > 0.55f else gesturePinch > 0.8f
        } else {
            triggerDown
        }
        if (intent != grabbing) {
            grabbing = intent
            if (grabbing) startCharging() else releaseBall()
        }

        if (grabbing) {
            val gloveSkin = session.currentGlove
            handCharge = min(
                handCharge + dt * (0.9f + gloveSkin.chargeBonus) * (1f + session.runChargePct / 100f),
                1f,
            )
            // 手上团着的雪球也按神器和隐藏特效放大，团的时候就能看出"这球贼大"
            val visualMul = (session.currentCharm?.ballScale ?: 1f) * session.runBallScale *
                (if (powerUpLeft > 0) specOf(pendingPowerUp).ballScale else 1f)
            handBall?.let { ball ->
                val scale = (0.3f + handCharge * 0.7f) * visualMul.coerceIn(1f, 12f)
                ball.components[TransformComponent::class.java]?.apply {
                    setScaleVector(Vector3(scale, scale, scale))
                    setEulerAngles(EulerAngles(handCharge * 200f, handCharge * 120f, 0f))
                    setPosition(hold)
                }
            }
        }
    }

    private fun startCharging() {
        handCharge = 0.02f
        if (handBall != null) return
        val ball = ModelEntity(
            MeshResource.createSphere(0.042f),
            UnlitMaterial.create().apply { setBaseColor(session.currentSnowball.color) },
        )
        ball.components[TransformComponent::class.java]?.apply {
            setScaleVector(Vector3(0.3f, 0.3f, 0.3f))
            setPosition(handBallPosition ?: Vector3(0f, 1.24f, -0.42f))
        }
        root?.addChild(ball)
        handBall = ball
    }

    /**
     * 松手：用最近 250ms 的手部位移算出抛出手速。
     * 慢慢放下就散掉，甩起来才有劲儿。
     */
    private fun releaseBall() {
        val ball = handBall ?: return
        handBall = null

        val firstSample = trail.firstOrNull()
        val lastSample = trail.lastOrNull()
        trail.clear()

        val velocity = if (firstSample != null && lastSample != null && lastSample.first > firstSample.first) {
            val seconds = (lastSample.first - firstSample.first) / 1_000_000_000f
            if (seconds >= 0.03f) {
                lastSample.second.plus(firstSample.second.times(-1f)).times(1f / seconds)
            } else {
                null
            }
        } else {
            null
        }

        val handSpeed = velocity?.let { sqrt(it.x * it.x + it.y * it.y + it.z * it.z) } ?: 0f
        // 必须真的甩出去才算投掷：手速不够就是"轻放"，雪团直接散掉，不会飞出去
        if (velocity != null && handSpeed < 2.2f) {
            ball.destroy()
            session.toast = "甩得太轻，雪团散了 —— 抡起胳膊再松手"
            return
        }
        if (velocity == null && handCharge < 0.35f) {
            ball.destroy()
            session.toast = "再握一会儿，雪团还没团实"
            return
        }

        val forward = activeForward
        val direction = if (velocity != null && handSpeed > 1f) {
            val unit = velocity.normalize()
            Vector3(
                forward.x * 0.4f + unit.x * 0.6f,
                forward.y * 0.4f + unit.y * 0.6f + 0.06f,
                forward.z * 0.4f + unit.z * 0.6f,
            ).normalize()
        } else {
            Vector3(forward.x, forward.y + 0.08f, forward.z).normalize()
        }

        val gloveSkin = session.currentGlove
        val power = if (velocity != null && handSpeed > 1f) {
            2.4f + handSpeed * 1.6f + handCharge * 2.4f + gloveSkin.throwBonus
        } else {
            // 没有追踪位姿（模拟器常见）就按蓄力给个基础速度
            6.5f + handCharge * 5f + gloveSkin.throwBonus
        }.coerceIn(4f, 30f)

        val rawOrigin = handBallPosition
        val origin = if (rawOrigin == null || rawOrigin.y < 0.6f) Vector3(0f, 1.3f, -0.45f) else rawOrigin

        // 隐藏特效管接下来的 3 球，用完才清掉
        val powerUp = if (powerUpLeft > 0) pendingPowerUp else null
        if (powerUp != null) {
            powerUpLeft--
            if (powerUpLeft > 0) {
                session.powerUp = "${powerUp.label}（还剩 $powerUpLeft 球）"
            } else {
                pendingPowerUp = null
                scoreX = 1
                // 特效吃完（3 次攻击），手套回到常态大小
                bigGloveRestoreAt = 0L
                applyGloveScale()
                session.powerUp = ""
            }
        }
        val spec = runSpec(charmSpec(specOf(powerUp)))

        val scale = (0.45f + handCharge * 0.55f) * spec.ballScale
        ball.components[TransformComponent::class.java]?.apply {
            setScaleVector(Vector3(scale, scale, scale))
            setEulerAngles(EulerAngles(0f, 0f, 0f))
            setPosition(origin)
        }
        // 手滑特效：出手方向随机偏 ±8°
        val throwDir = if (powerUp == PowerUp.WobblyShot) {
            rotateY(direction, (Random.nextFloat() - 0.5f) * 16f)
        } else {
            direction
        }
        flying.add(SnowballRuntime(ball, origin, throwDir.times(power), spec.hitRadius, 0f, 0.042f * scale))

        // 多球特效/多一颗球增益：额外补几颗，扇形散开，出手就能看见
        repeat(spec.extraBalls) { index ->
            val yaw = (index - (spec.extraBalls - 1) / 2f) * max(spec.spread, 12f)
            val child = ModelEntity(
                MeshResource.createSphere(0.042f),
                UnlitMaterial.create().apply { setBaseColor(session.currentSnowball.color) },
            )
            child.components[TransformComponent::class.java]?.apply {
                setScaleVector(Vector3(scale, scale, scale))
                // 稍微错开一点出生位置，别被主球完全挡住
                setPosition(origin.plus(Vector3(yaw * 0.012f, 0.03f + index * 0.02f, 0f)))
            }
            root?.addChild(child)
            flying.add(
                SnowballRuntime(child, origin, rotateY(throwDir, yaw).times(power), spec.hitRadius, 0f, 0.042f * scale),
            )
        }

        when (powerUp) {
            PowerUp.ShrinkBlocks -> {
                setBlocksShrunk(true)
                shrinkRestoreAt = System.nanoTime() + 2_600_000_000L
            }
            PowerUp.GiantBlocks -> {
                // 积木变大：视觉放大 2 倍，推起来更费劲
                blocks.forEach { block ->
                    block.entity.components[TransformComponent::class.java]
                        ?.setScaleVector(Vector3(2f, 2f, 2f))
                }
                shrinkRestoreAt = System.nanoTime() + 2_600_000_000L
            }
            PowerUp.DoubleScore -> scoreX = 2
            PowerUp.BigGlove -> {
                // 手套肉眼可见地变大（2.5 倍），不只是多几颗球
                bigGloveRestoreAt = System.nanoTime() + 8_000_000_000L
                applyGloveScale()
            }
            else -> Unit
        }
    }

    /** 各种隐藏特效对应的雪球参数（都调得夸张一点，一眼能看出变化）。 */
    private fun specOf(powerUp: PowerUp?): PowerSpec = when (powerUp) {
        null -> PowerSpec(1f, 0.06f, 0, 0f)
        // 巨大雪球：判定半径 0.55m，一球能扫掉半个桌子
        PowerUp.BigSnowball -> PowerSpec(6f, 0.55f, 0, 0f)
        PowerUp.TinySnowball -> PowerSpec(0.35f, 0.02f, 0, 0f)
        PowerUp.BigGlove -> PowerSpec(1.6f, 0.1f, 3, 9f)
        PowerUp.MultiShot -> PowerSpec(1.1f, 0.065f, 6, 9f)
        PowerUp.ShrinkBlocks -> PowerSpec(1.2f, 0.08f, 0, 0f)
        PowerUp.GiantBlocks -> PowerSpec(1.15f, 0.075f, 0, 0f)
        PowerUp.DoubleScore -> PowerSpec(1f, 0.06f, 0, 0f)
        PowerUp.WobblyShot -> PowerSpec(1f, 0.05f, 0, 0f)
    }

    /** 神器自带的常驻特效：在隐藏特效的基础上再叠一层。 */
    private fun charmSpec(base: PowerSpec): PowerSpec {
        val charm = session.currentCharm ?: return base
        val scaledRadius = base.hitRadius * (1f + (charm.ballScale - 1f) * 0.6f)
        return PowerSpec(
            ballScale = (base.ballScale * charm.ballScale).coerceAtMost(12f),
            hitRadius = scaledRadius.coerceAtMost(1f),
            extraBalls = base.extraBalls + charm.extraBalls,
            spread = if (base.spread > 0f) base.spread else 9f,
        )
    }

    /** 局内临时增益：多一颗球、雪球更大。 */
    private fun runSpec(base: PowerSpec): PowerSpec {
        if (session.runExtraBalls == 0 && session.runBallScale == 1f) return base
        return PowerSpec(
            ballScale = (base.ballScale * session.runBallScale).coerceAtMost(12f),
            hitRadius = base.hitRadius,
            extraBalls = base.extraBalls + session.runExtraBalls,
            spread = if (base.spread > 0f) base.spread else 9f,
        )
    }

    private fun rotateY(direction: Vector3, degrees: Float): Vector3 {
        val radians = degrees * PI.toFloat() / 180f
        val cosValue = cos(radians)
        val sinValue = sin(radians)
        return Vector3(
            direction.x * cosValue + direction.z * sinValue,
            direction.y,
            -direction.x * sinValue + direction.z * cosValue,
        )
    }

    /** 积木整体缩小 / 还原。 */
    private fun setBlocksShrunk(shrunk: Boolean) {
        val factor = if (shrunk) 0.45f else 1f
        for (block in blocks) {
            block.entity.components[TransformComponent::class.java]
                ?.setScaleVector(Vector3(factor, factor, factor))
            block.half = block.baseHalf.times(factor)
        }
    }

    // ---------------------------------------------------------------- 每帧

    /** 每帧推进：输入、落雪、雪球飞行、积木倒塌、回合切换。 */
    fun frame() {
        val now = System.nanoTime()
        if (lastFrameNanos == 0L) lastFrameNanos = now
        val dt = min((now - lastFrameNanos) / 1_000_000_000f, 0.05f)
        lastFrameNanos = now

        // 进度面板跟着展板和场景一起转
        syncSecretPanel()
        // 远处金色光点呼吸闪烁
        stepSecretGlow(now)

        // 每帧只建 2 件装饰，保证主线程始终能及时响应
        var built = 0
        while (built < 2 && buildQueue.isNotEmpty()) {
            buildQueue.removeAt(0).invoke()
            built++
        }

        // 失败界面 / 神器碎片提示页：只留飘雪和碎光
        if (session.gameOver || session.secretReward) {
            stepSnowfall(dt)
            stepBursts(dt)
            return
        }
        // 打完 BOSS 的三选一、恭喜页：等玩家挑完再开下一局
        if (buffPending || session.bossVictory.isNotEmpty()) {
            stepSnowfall(dt)
            stepBursts(dt)
            return
        }

        stepInput(now, dt)
        syncGloveScale()

        // 特效提示到点自动收起
        if (fxUntilNanos > 0 && now > fxUntilNanos) {
            fxUntilNanos = 0
            session.fxTitle = ""
            session.fxDetail = ""
        }
        stepSnowfall(dt)
        stepBursts(dt)
        stepSnowballs(dt)
        stepBlocks(dt)
        stepBoss(now)
        stepBossTimer(now)
        stepBossAttack(dt, now)
        checkRound(dt)
        stepShopPanel(now)

        // 左摇杆走位（上下左右平移场地），右摇杆转身；方向按当前朝向换算，转身后前后才跟手
        if (stickMoveX != 0f || stickMoveY != 0f) {
            val yawRad = panoYaw * PI.toFloat() / 180f
            val cosYaw = cos(yawRad)
            val sinYaw = sin(yawRad)
            val worldX = -stickMoveX * cosYaw - stickMoveY * sinYaw
            val worldZ = -stickMoveX * sinYaw + stickMoveY * cosYaw
            sceneOffsetX = (sceneOffsetX + worldX * dt * 1.3f).coerceIn(-2.6f, 2.6f)
            // 正向 = 往雪原深处走，负向 = 往身后走
            sceneOffsetZ = (sceneOffsetZ + worldZ * dt * 1.3f).coerceIn(-2.6f, 2.0f)
        }
        // 转身交给玩家自己用头/身体转：摇杆不再旋转任何东西，场景物体全部静止
        panoLocalX = sceneOffsetX
        panoLocalZ = sceneOffsetZ
        panoramaRoot?.components?.get(TransformComponent::class.java)?.apply {
            setPosition(Vector3(panoLocalX, 0f, panoLocalZ))
            setEulerAngles(EulerAngles(0f, 0f, 0f))
        }
        root?.components?.get(TransformComponent::class.java)?.apply {
            setPosition(Vector3(0f, 0f, 0f))
            setEulerAngles(EulerAngles(0f, 0f, 0f))
        }
        stepPowerRestore(now)
    }

    /** 特效到点还原：积木恢复大小、手套缩回原样。 */
    private fun stepPowerRestore(now: Long) {
        if (shrinkRestoreAt != 0L && now >= shrinkRestoreAt) {
            setBlocksShrunk(false)
            shrinkRestoreAt = 0L
        }
        if (bigGloveRestoreAt != 0L && now >= bigGloveRestoreAt) {
            bigGloveRestoreAt = 0L
            applyGloveScale()
        }
    }

    private fun stepShopPanel(now: Long) {
        val panel = shopPanel ?: return
        if (panel.enabled && now > shopCloseAt) {
            panel.enabled = false
            shopVisible = false
            session.shopOpen = false
        }
    }

    private fun stepSnowfall(dt: Float) {
        for (flake in snowflakes) {
            var y = flake.position.y - flake.speed * weather.fallSpeed * dt
            var x = flake.position.x + weather.windX * 0.35f * dt
            if (y < 0.05f) {
                y = 6.8f + Random.nextFloat() * 1.5f
                x = Random.nextFloat() * 22f - 11f
            }
            if (x > 11f) x = -11f
            flake.position = Vector3(x, y, flake.position.z)
            flake.entity.components[TransformComponent::class.java]?.setPosition(flake.position)
        }
    }

    private fun stepSnowballs(dt: Float) {
        val iterator = flying.iterator()
        while (iterator.hasNext()) {
            val ball = iterator.next()
            val previous = ball.position
            ball.velocity = Vector3(
                ball.velocity.x + weather.windX * 0.22f * dt,
                ball.velocity.y - 5f * dt,
                ball.velocity.z,
            )
            ball.position = ball.position.plus(ball.velocity.times(dt))
            ball.entity.components[TransformComponent::class.java]?.setPosition(ball.position)
            ball.age += dt
            ball.entity.components[TransformComponent::class.java]?.setEulerAngles(
                EulerAngles(ball.age * 360f, 0f, 0f),
            )

            // 一帧可能飞十几厘米，分段检测避免穿模
            var hit = false
            val dx = ball.position.x - previous.x
            val dy = ball.position.y - previous.y
            val dz = ball.position.z - previous.z
            val distance = sqrt(dx * dx + dy * dy + dz * dz)
            val steps = max(1, (distance / 0.03f).toInt() + 1)
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val sample = Vector3(
                    previous.x + (ball.position.x - previous.x) * t,
                    previous.y + (ball.position.y - previous.y) * t,
                    previous.z + (ball.position.z - previous.z) * t,
                )
                if (hitTest(sample, ball.hitRadius)) {
                    hit = true
                    break
                }
            }
            if (hit) {
                ball.entity.destroy()
                iterator.remove()
                continue
            }

            // 碰到地面或桌面就消失：按整颗球的半径算，球体不会扎进地面/台面
            val touchesGround = ball.position.y - ball.visualRadius <= groundTop + 0.02f
            val touchesTable = ball.position.y - ball.visualRadius <= tableTop + 0.02f &&
                kotlin.math.abs(ball.position.x) < 1.25f &&
                ball.position.z < tableZ + 0.5f &&
                ball.position.z > tableZ - 0.5f
            if (touchesGround || touchesTable || ball.age > 5f) {
                ball.entity.destroy()
                iterator.remove()
            }
        }
    }

    /** 球心与积木的 AABB 相交测试；命中积木就给一个掀翻的初速度。 */
    private fun hitTest(center: Vector3, radius: Float): Boolean {
        // 远处藏着的秘密点：砸中就把这个点解锁
        val secret = secrets.firstOrNull { dist(center, secretWorld(it.position)) < it.radius + radius }
        if (secret != null) {
            claimSecret(secret)
            return true
        }

        // BOSS 关：先看有没有砸到 BOSS，弱点伤害翻三倍（弱点精通再 +1）
        boss?.let { runtime ->
            if (dist(center, runtime.weakCenter) < runtime.weakRadius + radius) {
                damageBoss(3 + session.runWeakBonus)
                return true
            }
            if (dist(center, runtime.headCenter) < runtime.headRadius + radius ||
                dist(center, runtime.bodyCenter) < runtime.bodyRadius + radius
            ) {
                damageBoss(1)
                return true
            }
        }

        // 摊位和冰块不再响应雪球，避免误触切 MR / 弹商店（改用按键操作）
        // 一个雪球可以同时掀翻范围内所有积木（雪球变大 / 积木缩小时更明显）
        val charmMul = session.currentCharm?.scoreMul ?: 1
        var hitsThisBall = 0
        for (block in blocks) {
            if (block.fallen || block.hit) continue
            val p = block.position
            val h = block.half
            if (center.x > p.x - h.x - radius && center.x < p.x + h.x + radius &&
                center.y > p.y - h.y - radius && center.y < p.y + h.y + radius &&
                center.z > p.z - h.z - radius && center.z < p.z + h.z + radius
            ) {
                block.velocity = Vector3(
                    (center.x - p.x).coerceIn(-1f, 1f) * 1.4f,
                    2.2f,
                    Random.nextFloat() * 0.8f + 0.6f,
                )
                block.angular = Vector3(
                    Random.nextFloat() * 240f - 120f,
                    Random.nextFloat() * 120f - 60f,
                    Random.nextFloat() * 240f - 120f,
                )
                block.hit = true
                hitsThisBall++
                if (roundFirstHitAt == 0L) roundFirstHitAt = System.nanoTime()
                // 每块 1.95 分（在 2.6 基础上再降 25%），用小数累积，攒够一分再加
                scoreCarry += 1.95f * scoreX * charmMul * session.runScorePct / 100f
                val award = scoreCarry.toInt()
                if (award > 0) {
                    scoreCarry -= award
                    session.addScore(award)
                }
                block.powerUp?.let { grantPowerUp(it) }
            }
        }
        if (hitsThisBall > 0) {
            SoundFx.playHit()
            session.knockedDown = blocks.count { it.hit }
            session.registerBallHits(hitsThisBall)
            if (pendingPowerUp == null) session.toast = pickPraise()
        }
        return hitsThisBall > 0
    }

    /** 两点距离，BOSS 判定用。 */
    private fun dist(a: Vector3, b: Vector3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** 吃到隐藏特效：留到下一次攻击时生效，同时给文字和声音提示。 */
    private fun grantPowerUp(powerUp: PowerUp) {
        pendingPowerUp = powerUp
        powerUpLeft = 3
        session.powerUp = "${powerUp.label}（3 球）"
        session.toast = "雪运！接下来 3 球都是：${powerUp.label}"
        session.fxTitle = "触发隐藏特效"
        val detail = when (powerUp) {
            PowerUp.BigSnowball -> "雪球巨大化，一球能扫掉半个桌子"
            PowerUp.TinySnowball -> "雪球变迷你，判定更小，考验准头"
            PowerUp.BigGlove -> "手套变大，一次甩出三颗雪球"
            PowerUp.ShrinkBlocks -> "积木缩小，一球能扫倒一片"
            PowerUp.GiantBlocks -> "积木变大，推起来更费劲"
            PowerUp.MultiShot -> "一次飞出五颗雪球"
            PowerUp.DoubleScore -> "接下来 3 球积分翻倍"
            PowerUp.WobblyShot -> "手滑了，出手方向会偏"
        }
        session.fxDetail = detail
        // 积木特效只走右侧文字提示，4 秒后自动收起，不打断游戏
        session.registerPowerUp()
        SoundFx.playPower()
        fxUntilNanos = System.nanoTime() + 4_000_000_000L
    }

    private fun stepBlocks(dt: Float) {
        var changed = false
        for (block in blocks) {
            if (!block.hit || block.fallen) continue
            block.velocity = Vector3(block.velocity.x, block.velocity.y - 9.8f * dt, block.velocity.z)
            block.position = block.position.plus(block.velocity.times(dt))
            block.tiltX += block.angular.x * dt
            block.tiltZ += block.angular.z * dt
            val transform = block.entity.components[TransformComponent::class.java] ?: continue
            transform.setPosition(block.position)
            transform.setEulerAngles(EulerAngles(block.tiltX, 0f, block.tiltZ))
            if (block.position.y < groundTop + 0.12f) {
                block.fallen = true
                changed = true
            }
        }
        if (changed) {
            session.knockedDown = blocks.count { it.hit }
        }
    }

    private fun checkRound(dt: Float) {
        if (roundCleared) {
            if ((System.nanoTime() - roundResetAt) / 1_000_000_000f > 2.2f) {
                clearRound()
                spawnRound()
            }
            return
        }
        // BOSS 没打倒就一直打，不算全倒
        if (boss != null) return
        if (blocks.isEmpty()) return
        val allHit = blocks.all { it.hit }
        if (allHit) {
            roundCleared = true
            roundResetAt = System.nanoTime()
            session.toast = "全倒了，漂亮！"
            session.registerAllClear()
            SoundFx.playCheer()
        }
    }

    private fun clearRound() {
        blocks.forEach { it.entity.destroy() }
        blocks.clear()
        boss?.root?.destroy()
        boss = null
        bossDeadline = 0L
        session.bossActive = false
        session.bossHp = 0
        session.bossMax = 0
        session.bossTimeLeft = 0
        session.bossName = ""
        bossBalls.forEach { it.entity.destroy() }
        bossBalls.clear()
        nextBossAttackAt = 0L
        flying.forEach { it.entity.destroy() }
        flying.clear()
        roundFirstHitAt = 0L
        roundCleared = false
        session.knockedDown = 0

        // 换局时清掉没吃完的特效，免得跨局生效
        pendingPowerUp = null
        powerUpLeft = 0
        scoreX = 1
        session.powerUp = ""
        shrinkRestoreAt = 0L
        bigGloveRestoreAt = 0L
    }

    /** 按字符画摆一局积木，造型从 100 种里洗牌抽取，一局一个样，最多 15 块。 */
    private fun spawnRound() {
        val sceneRoot = root ?: return
        // 兜底：万一被重复调用，先把上一局清干净，别叠在一起
        blocks.forEach { it.entity.destroy() }
        blocks.clear()
        // 收掉上一局的雪人王（正常流程里它已经被打掉了）
        boss?.root?.destroy()
        boss = null
        session.bossActive = false
        session.bossHp = 0
        session.bossMax = 0
        session.bossName = ""

        // 局数 +1：50 局一轮，每 5 局来一只 BOSS，10 种轮着上
        val rounds = session.nextRound()
        val roundInCycle = ((rounds - 1) % 50) + 1
        rollWeather()
        if (roundInCycle % 5 == 0) {
            spawnBossRound(sceneRoot, roundInCycle / 5 - 1)
            return
        }

        val layout = BlockLayouts.all[layoutDeck.next()]
        session.roundName = layout.name

        val rows = layout.rows
        val height = rows.size
        val width = rows.maxOf { it.length }
        var colorIndex = 0

        rows.forEachIndexed { rowIndex, row ->
            row.forEachIndexed { colIndex, char ->
                if (blocks.size >= BlockLayouts.MAX_BLOCKS) return@forEachIndexed
                val shape = layout.forcedShape ?: when (char) {
                    '#' -> BlockShape.Box
                    else -> null
                } ?: return@forEachIndexed

                val (mesh, half) = when (shape) {
                    BlockShape.Box -> {
                        // 每块都缩一圈留出缝隙，相邻面不共面就不会闪
                        val w = cellW - 0.05f
                        val h = cellH - 0.05f
                        val d = cellD - 0.05f
                        MeshResource.createBox(Vector3(w, h, d), 0.02f) to Vector3(w / 2f, h / 2f, d / 2f)
                    }
                    BlockShape.Sphere -> {
                        val radius = (cellH - 0.05f) / 2f
                        MeshResource.createSphere(radius) to Vector3(radius, radius, radius)
                    }
                    BlockShape.Cylinder -> {
                        // 圆筒造型堆叠时会闪，统一换成方块
                        val w = cellW - 0.05f
                        val h = cellH - 0.05f
                        val d = cellD - 0.05f
                        MeshResource.createBox(Vector3(w, h, d), 0.02f) to Vector3(w / 2f, h / 2f, d / 2f)
                    }
                }

                val x = (colIndex - (width - 1) / 2f) * cellW
                val baseY = (height - 1 - rowIndex) * cellH
                // 抬高 8mm，避免积木底面和台面几乎共面导致闪烁
                val position = Vector3(x, tableTop + baseY + half.y + 0.008f, tableZ)
                val color = layout.colors[colorIndex++ % layout.colors.size]

                val entity = ModelEntity(mesh, mat(color))
                entity.setName("block_${rowIndex}_$colIndex")
                entity.components[TransformComponent::class.java]?.setPosition(position)
                sceneRoot.addChild(entity)
                // 大约 1/25 的积木里藏着特效，纯概率，不给任何外观提示
                val powerUp = if (Random.nextInt(25) == 0) PowerUp.values().random() else null
                blocks.add(BlockRuntime(entity, position, half, half, powerUp))
            }
        }

        session.totalBlocks = blocks.size
        session.knockedDown = 0
        roundFirstHitAt = 0L
        session.toast = "本局造型：${layout.name}｜天气：${weather.label}"
    }

    // ------------------------------------------------------------ BOSS 关

    /** 10 只 BOSS 的名字和弱点提示，和商店图鉴共用一份。 */
    private val bossNames = BossRoster.names

    private val bossHints = BossRoster.hints

    /** 一只 BOSS 站在桌子后面，身体/头/弱点三处判定。 */
    private fun spawnBossRound(sceneRoot: Entity, index: Int) {
        val baseZ = tableZ - 1.35f
        val group = Entity()
        group.setName("boss_$index")
        sceneRoot.addChild(group)

        val parts = mutableListOf<Entity>()
        val grayFur = Color4(0.62f, 0.64f, 0.68f, 1f)
        val brownFur = Color4(0.45f, 0.31f, 0.21f, 1f)
        val pink = Color4(0.96f, 0.62f, 0.70f, 1f)

        fun ball(
            r: Float, color: Color4, x: Float, y: Float, z: Float,
            sx: Float = 1f, sy: Float = 1f, sz: Float = 1f, big: Boolean = false,
        ): Entity {
            val scale = if (sx != 1f || sy != 1f || sz != 1f) Vector3(sx, sy, sz) else null
            val e = addModel(group, MeshResource.createSphere(r), color, Vector3(x, y, baseZ + z), null, scale)
            if (big) parts.add(e)
            return e
        }

        fun box(
            w: Float, h: Float, d: Float, color: Color4, x: Float, y: Float, z: Float,
            rot: EulerAngles? = null, big: Boolean = false,
        ): Entity {
            val e = addModel(group, MeshResource.createBox(Vector3(w, h, d), 0.02f), color, Vector3(x, y, baseZ + z), rot)
            if (big) parts.add(e)
            return e
        }

        fun cone(
            r: Float, h: Float, color: Color4, x: Float, y: Float, z: Float,
            rot: EulerAngles? = null, big: Boolean = false,
        ): Entity {
            val e = addModel(group, MeshResource.createCone(r, h), color, Vector3(x, y, baseZ + z), rot)
            if (big) parts.add(e)
            return e
        }

        fun cyl(
            r: Float, h: Float, color: Color4, x: Float, y: Float, z: Float,
            rot: EulerAngles? = null, big: Boolean = false,
        ): Entity {
            val e = addModel(group, MeshResource.createCylinder(r, h), color, Vector3(x, y, baseZ + z), rot)
            if (big) parts.add(e)
            return e
        }

        var bodyC = Vector3(0f, 1.1f, baseZ)
        var bodyR = 0.55f
        var headC = Vector3(0f, 1.8f, baseZ)
        var headR = 0.4f
        var weakC = Vector3(0f, 1.75f, baseZ + 0.45f)
        var weakR = 0.18f

        when (index) {
            // 0 雪人王：三层雪球 + 王冠 + 胡萝卜鼻子
            0 -> {
                ball(0.62f, snowShadeColor, 0f, 0.62f, 0f, big = true)
                ball(0.46f, snowColor, 0f, 1.42f, 0f, big = true)
                ball(0.31f, snowColor, 0f, 2.02f, 0f)
                ball(0.05f, coalColor, -0.11f, 2.10f, 0.27f)
                ball(0.05f, coalColor, 0.11f, 2.10f, 0.27f)
                cyl(0.24f, 0.07f, goldColor, 0f, 2.34f, 0f, big = true)
                listOf(-0.15f, 0f, 0.15f).forEach { dx ->
                    cone(0.05f, 0.14f, goldColor, dx, 2.43f, 0f)
                }
                cone(0.075f, 0.34f, carrotColor, 0f, 2.0f, 0.34f, EulerAngles(90f, 0f, 0f))
                box(0.86f, 0.1f, 0.1f, redColor, 0f, 1.78f, 0.26f)
                ball(0.22f, snowColor, -0.58f, 1.36f, 0.1f, big = true)
                ball(0.22f, snowColor, 0.58f, 1.36f, 0.1f, big = true)
                bodyC = Vector3(0f, 1.42f, baseZ); bodyR = 0.50f
                headC = Vector3(0f, 2.02f, baseZ); headR = 0.33f
                weakC = Vector3(0f, 2.0f, baseZ + 0.42f); weakR = 0.20f
            }
            // 1 雪兔大王：圆身子 + 两只长耳朵
            1 -> {
                ball(0.55f, snowColor, 0f, 0.65f, -0.02f, sy = 1.1f, big = true)
                ball(0.42f, snowColor, 0f, 1.55f, 0.02f, big = true)
                ball(0.05f, coalColor, -0.15f, 1.63f, 0.38f)
                ball(0.05f, coalColor, 0.15f, 1.63f, 0.38f)
                ball(0.07f, pink, 0f, 1.5f, 0.42f)
                // 长耳朵：白色外耳 + 粉色内耳
                cyl(0.1f, 0.8f, snowColor, -0.18f, 2.2f, 0f, EulerAngles(0f, 0f, 10f), big = true)
                cyl(0.1f, 0.8f, snowColor, 0.18f, 2.2f, 0f, EulerAngles(0f, 0f, -10f), big = true)
                cyl(0.05f, 0.62f, pink, -0.18f, 2.18f, 0.06f, EulerAngles(0f, 0f, 10f))
                cyl(0.05f, 0.62f, pink, 0.18f, 2.18f, 0.06f, EulerAngles(0f, 0f, -10f))
                // 尾巴和脚
                ball(0.14f, snowColor, 0f, 0.5f, -0.55f)
                ball(0.17f, snowColor, -0.22f, 0.12f, 0.3f, sy = 0.6f)
                ball(0.17f, snowColor, 0.22f, 0.12f, 0.3f, sy = 0.6f)
                bodyC = Vector3(0f, 0.85f, baseZ); bodyR = 0.55f
                headC = Vector3(0f, 1.55f, baseZ); headR = 0.44f
                weakC = Vector3(0f, 1.5f, baseZ + 0.44f); weakR = 0.17f
            }
            // 2 驯鹿头目：鹿角 + 长吻 + 红鼻子
            2 -> {
                ball(0.6f, brownFur, 0f, 0.72f, 0f, sy = 1.05f, big = true)
                ball(0.4f, brownFur, 0f, 1.62f, 0.1f, big = true)
                box(0.3f, 0.24f, 0.34f, brownFur, 0f, 1.5f, 0.36f)
                ball(0.09f, redColor, 0f, 1.5f, 0.55f)
                ball(0.05f, coalColor, -0.16f, 1.72f, 0.38f)
                ball(0.05f, coalColor, 0.16f, 1.72f, 0.38f)
                // 鹿角：主枝 + 分叉
                cyl(0.05f, 0.5f, woodColor, -0.24f, 2.02f, 0.05f, EulerAngles(0f, 0f, 20f), big = true)
                cyl(0.05f, 0.5f, woodColor, 0.24f, 2.02f, 0.05f, EulerAngles(0f, 0f, -20f), big = true)
                cyl(0.035f, 0.3f, woodColor, -0.4f, 2.25f, 0.05f, EulerAngles(0f, 0f, 55f))
                cyl(0.035f, 0.3f, woodColor, 0.4f, 2.25f, 0.05f, EulerAngles(0f, 0f, -55f))
                cone(0.08f, 0.22f, brownFur, -0.34f, 1.8f, 0.05f, EulerAngles(0f, 0f, 75f))
                cone(0.08f, 0.22f, brownFur, 0.34f, 1.8f, 0.05f, EulerAngles(0f, 0f, -75f))
                // 四条腿
                listOf(-0.32f, 0.32f).forEach { dx ->
                    listOf(-0.26f, 0.3f).forEach { dz ->
                        cyl(0.09f, 0.55f, brownFur, dx, 0.28f, dz)
                    }
                }
                bodyC = Vector3(0f, 1.0f, baseZ); bodyR = 0.58f
                headC = Vector3(0f, 1.62f, baseZ); headR = 0.42f
                weakC = Vector3(0f, 1.5f, baseZ + 0.55f); weakR = 0.19f
            }
            // 3 北极熊：宽身子 + 小圆耳 + 黑鼻头
            3 -> {
                ball(0.66f, snowColor, 0f, 0.8f, 0f, sx = 1.15f, big = true)
                ball(0.4f, snowColor, 0f, 1.7f, 0.12f, big = true)
                ball(0.12f, snowColor, -0.28f, 1.96f, 0.06f)
                ball(0.12f, snowColor, 0.28f, 1.96f, 0.06f)
                ball(0.2f, snowShadeColor, 0f, 1.62f, 0.38f, sx = 1.3f, sy = 0.9f)
                ball(0.09f, coalColor, 0f, 1.64f, 0.56f)
                ball(0.05f, coalColor, -0.14f, 1.8f, 0.4f)
                ball(0.05f, coalColor, 0.14f, 1.8f, 0.4f)
                ball(0.26f, snowColor, -0.78f, 1.05f, 0.05f, big = true)
                ball(0.26f, snowColor, 0.78f, 1.05f, 0.05f, big = true)
                box(0.34f, 0.18f, 0.42f, snowShadeColor, -0.36f, 0.09f, 0.22f)
                box(0.34f, 0.18f, 0.42f, snowShadeColor, 0.36f, 0.09f, 0.22f)
                bodyC = Vector3(0f, 1.1f, baseZ); bodyR = 0.62f
                headC = Vector3(0f, 1.7f, baseZ); headR = 0.42f
                weakC = Vector3(0f, 1.64f, baseZ + 0.56f); weakR = 0.19f
            }
            // 4 企鹅帮主：黑身子白肚子 + 橙嘴
            4 -> {
                ball(0.6f, coalColor, 0f, 0.9f, 0f, sy = 1.2f, sz = 0.9f, big = true)
                ball(0.48f, snowColor, 0f, 0.82f, 0.22f, sx = 0.9f, sy = 1.05f, sz = 0.6f)
                ball(0.32f, coalColor, 0f, 1.78f, 0.02f)
                ball(0.22f, snowColor, 0f, 1.74f, 0.2f, sy = 0.85f, sz = 0.5f)
                ball(0.05f, coalColor, -0.11f, 1.88f, 0.3f)
                ball(0.05f, coalColor, 0.11f, 1.88f, 0.3f)
                cone(0.1f, 0.28f, carrotColor, 0f, 1.72f, 0.4f, EulerAngles(90f, 0f, 0f))
                box(0.1f, 0.55f, 0.3f, coalColor, -0.62f, 1.0f, 0f, EulerAngles(0f, 0f, 14f), big = true)
                box(0.1f, 0.55f, 0.3f, coalColor, 0.62f, 1.0f, 0f, EulerAngles(0f, 0f, -14f), big = true)
                box(0.26f, 0.08f, 0.36f, carrotColor, -0.2f, 0.05f, 0.2f)
                box(0.26f, 0.08f, 0.36f, carrotColor, 0.2f, 0.05f, 0.2f)
                bodyC = Vector3(0f, 1.0f, baseZ); bodyR = 0.6f
                headC = Vector3(0f, 1.78f, baseZ); headR = 0.34f
                weakC = Vector3(0f, 1.72f, baseZ + 0.5f); weakR = 0.18f
            }
            // 5 猫头鹰：大眼圈 + 耳羽 + 橙嘴
            5 -> {
                ball(0.58f, Color4(0.55f, 0.48f, 0.40f, 1f), 0f, 0.95f, 0f, sy = 1.15f, big = true)
                ball(0.44f, grayFur, 0f, 1.78f, 0.02f, big = true)
                ball(0.17f, snowColor, -0.17f, 1.86f, 0.36f, sz = 0.5f)
                ball(0.17f, snowColor, 0.17f, 1.86f, 0.36f, sz = 0.5f)
                ball(0.08f, coalColor, -0.17f, 1.86f, 0.47f)
                ball(0.08f, coalColor, 0.17f, 1.86f, 0.47f)
                cone(0.09f, 0.24f, carrotColor, 0f, 1.72f, 0.4f, EulerAngles(90f, 0f, 0f))
                cone(0.09f, 0.24f, grayFur, -0.3f, 2.14f, 0f, EulerAngles(0f, 0f, 25f))
                cone(0.09f, 0.24f, grayFur, 0.3f, 2.14f, 0f, EulerAngles(0f, 0f, -25f))
                box(0.12f, 0.62f, 0.4f, grayFur, -0.6f, 1.05f, 0f, EulerAngles(0f, 0f, 10f), big = true)
                box(0.12f, 0.62f, 0.4f, grayFur, 0.6f, 1.05f, 0f, EulerAngles(0f, 0f, -10f), big = true)
                bodyC = Vector3(0f, 1.05f, baseZ); bodyR = 0.56f
                headC = Vector3(0f, 1.78f, baseZ); headR = 0.44f
                weakC = Vector3(0f, 1.72f, baseZ + 0.48f); weakR = 0.17f
            }
            // 6 雪狼：尖耳 + 长吻 + 尾巴
            6 -> {
                ball(0.55f, grayFur, 0f, 0.78f, -0.1f, sx = 1.2f, sy = 0.95f, big = true)
                ball(0.38f, grayFur, 0f, 1.62f, 0.14f, big = true)
                box(0.26f, 0.22f, 0.34f, grayFur, 0f, 1.52f, 0.42f)
                ball(0.07f, coalColor, 0f, 1.54f, 0.6f)
                ball(0.035f, goldColor, -0.15f, 1.72f, 0.42f)
                ball(0.035f, goldColor, 0.15f, 1.72f, 0.42f)
                cone(0.09f, 0.28f, grayFur, -0.2f, 1.98f, 0.08f, EulerAngles(0f, 0f, 12f))
                cone(0.09f, 0.28f, grayFur, 0.2f, 1.98f, 0.08f, EulerAngles(0f, 0f, -12f))
                cone(0.12f, 0.7f, grayFur, 0f, 0.9f, -0.8f, EulerAngles(-60f, 0f, 0f))
                listOf(-0.3f, 0.3f).forEach { dx ->
                    listOf(-0.32f, 0.3f).forEach { dz ->
                        cyl(0.08f, 0.5f, grayFur, dx, 0.28f, dz)
                    }
                }
                bodyC = Vector3(0f, 1.0f, baseZ); bodyR = 0.58f
                headC = Vector3(0f, 1.62f, baseZ); headR = 0.4f
                weakC = Vector3(0f, 1.54f, baseZ + 0.6f); weakR = 0.18f
            }
            // 7 雪怪：巨身 + 双角 + 大拳头
            7 -> {
                ball(0.75f, snowColor, 0f, 0.95f, 0f, big = true)
                ball(0.45f, snowColor, 0f, 2.0f, 0.05f, big = true)
                cone(0.1f, 0.36f, snowShadeColor, -0.26f, 2.42f, 0f, EulerAngles(0f, 0f, 22f))
                cone(0.1f, 0.36f, snowShadeColor, 0.26f, 2.42f, 0f, EulerAngles(0f, 0f, -22f))
                box(0.5f, 0.08f, 0.1f, snowShadeColor, 0f, 2.17f, 0.36f)
                ball(0.08f, iceColor, 0f, 1.96f, 0.46f)
                box(0.3f, 0.06f, 0.08f, coalColor, 0f, 1.8f, 0.44f)
                ball(0.3f, snowColor, -0.9f, 1.15f, 0.05f, big = true)
                ball(0.3f, snowColor, 0.9f, 1.15f, 0.05f, big = true)
                ball(0.24f, snowColor, -1.08f, 0.7f, 0.12f)
                ball(0.24f, snowColor, 1.08f, 0.7f, 0.12f)
                bodyC = Vector3(0f, 1.1f, baseZ); bodyR = 0.7f
                headC = Vector3(0f, 2.0f, baseZ); headR = 0.46f
                weakC = Vector3(0f, 1.96f, baseZ + 0.48f); weakR = 0.19f
            }
            // 8 冰霜巨龙：长脖子 + 角 + 翅膀 + 冰晶
            8 -> {
                ball(0.7f, iceColor, 0f, 1.0f, -0.1f, sx = 1.25f, sy = 0.95f, big = true)
                cyl(0.22f, 0.8f, iceColor, 0f, 1.65f, 0.15f, EulerAngles(20f, 0f, 0f), big = true)
                box(0.44f, 0.34f, 0.55f, iceColor, 0f, 2.02f, 0.45f, big = true)
                box(0.3f, 0.22f, 0.3f, Color4(0.86f, 0.95f, 1f, 1f), 0f, 1.94f, 0.74f)
                cone(0.08f, 0.32f, snowColor, -0.2f, 2.3f, 0.3f, EulerAngles(0f, 0f, 18f))
                cone(0.08f, 0.32f, snowColor, 0.2f, 2.3f, 0.3f, EulerAngles(0f, 0f, -18f))
                ball(0.06f, goldColor, -0.15f, 2.1f, 0.62f)
                ball(0.06f, goldColor, 0.15f, 2.1f, 0.62f)
                box(0.12f, 0.9f, 0.7f, Color4(0.72f, 0.9f, 1f, 1f), -0.86f, 1.55f, -0.2f, EulerAngles(0f, 0f, 20f), big = true)
                box(0.12f, 0.9f, 0.7f, Color4(0.72f, 0.9f, 1f, 1f), 0.86f, 1.55f, -0.2f, EulerAngles(0f, 0f, -20f), big = true)
                cone(0.16f, 1.0f, iceColor, 0f, 1.0f, -1.0f, EulerAngles(-65f, 0f, 0f))
                ball(0.12f, snowColor, 0f, 2.0f, 0.88f)
                bodyC = Vector3(0f, 1.2f, baseZ); bodyR = 0.68f
                headC = Vector3(0f, 2.02f, baseZ); headR = 0.4f
                weakC = Vector3(0f, 2.0f, baseZ + 0.88f); weakR = 0.2f
            }
            // 9 雪人王·终：巨型雪人 + 王冠 + 红披风
            else -> {
                ball(0.8f, snowShadeColor, 0f, 0.8f, 0f, big = true)
                ball(0.58f, snowColor, 0f, 1.85f, 0f, big = true)
                ball(0.4f, snowColor, 0f, 2.55f, 0f, big = true)
                ball(0.06f, coalColor, -0.14f, 2.63f, 0.34f)
                ball(0.06f, coalColor, 0.14f, 2.63f, 0.34f)
                cyl(0.3f, 0.09f, goldColor, 0f, 2.96f, 0f, big = true)
                listOf(-0.18f, 0f, 0.18f).forEach { dx ->
                    cone(0.06f, 0.18f, goldColor, dx, 3.07f, 0f)
                }
                cone(0.08f, 0.36f, carrotColor, 0f, 2.52f, 0.44f, EulerAngles(90f, 0f, 0f))
                box(0.95f, 0.12f, 0.12f, redColor, 0f, 2.28f, 0.3f)
                box(1.5f, 1.0f, 0.08f, redColor, 0f, 1.55f, -0.58f)
                ball(0.26f, snowColor, -0.72f, 1.7f, 0.1f, big = true)
                ball(0.26f, snowColor, 0.72f, 1.7f, 0.1f, big = true)
                bodyC = Vector3(0f, 1.5f, baseZ); bodyR = 0.72f
                headC = Vector3(0f, 2.55f, baseZ); headR = 0.42f
                weakC = Vector3(0f, 2.52f, baseZ + 0.54f); weakR = 0.2f
            }
        }

        // ---- 表情：原先的眼睛几乎都陷在头部球体里，远看等于没眼睛。
        // 这里把眼睛凸到脸面之外，再按每只 BOSS 的脾气配不同的眉毛和嘴。
        fun eye(dx: Float, y: Float, z: Float, r: Float, pupilZ: Float, pupil: Color4, slit: Boolean = false) {
            ball(r, snowColor, dx, y, z)
            if (slit) {
                box(0.022f, 0.085f, 0.02f, pupil, dx, y, pupilZ)
            } else {
                ball(r * 0.55f, pupil, dx, y + r * 0.04f, pupilZ)
            }
        }

        fun eyePair(y: Float, z: Float, gap: Float, r: Float, pupil: Color4 = coalColor, pupilZ: Float? = null) {
            val pz = pupilZ ?: (z + r * 0.75f)
            eye(-gap, y, z, r, pz, pupil)
            eye(gap, y, z, r, pz, pupil)
        }

        // 愤怒的斜眉：内低外高，看着更有压迫力
        fun brow(y: Float, z: Float, gap: Float, w: Float, color: Color4, angle: Float = 14f) {
            box(w, 0.045f, 0.035f, color, -gap, y, z, EulerAngles(0f, 0f, -angle))
            box(w, 0.045f, 0.035f, color, gap, y, z, EulerAngles(0f, 0f, angle))
        }

        // 嘴：一道深色口缝，可选两颗从上往下龇的牙
        fun mouth(y: Float, z: Float, w: Float, fangs: Boolean = false, color: Color4 = coalColor) {
            box(w, 0.045f, 0.03f, color, 0f, y, z)
            if (fangs) {
                listOf(-w * 0.27f, w * 0.27f).forEach { dx ->
                    cone(0.028f, 0.1f, snowColor, dx, y - 0.02f, z + 0.012f, EulerAngles(180f, 0f, 0f))
                }
            }
        }

        val angryIce = Color4(0.72f, 0.9f, 1f, 1f)
        when (index) {
            // 雪人王：黑豆眼 + 煤块斜眉 + 一条抿紧的煤缝嘴
            0 -> {
                eyePair(2.12f, 0.27f, 0.115f, 0.055f)
                brow(2.21f, 0.26f, 0.125f, 0.11f, coalColor, 16f)
                mouth(1.90f, 0.29f, 0.17f)
            }
            // 雪兔大王：圆眼 + 粉鼻 + 两颗大门牙
            1 -> {
                eyePair(1.66f, 0.39f, 0.17f, 0.07f)
                brow(1.77f, 0.36f, 0.18f, 0.1f, snowShadeColor, 15f)
                box(0.11f, 0.03f, 0.025f, coalColor, 0f, 1.44f, 0.42f)
                box(0.06f, 0.09f, 0.03f, snowColor, -0.032f, 1.385f, 0.43f)
                box(0.06f, 0.09f, 0.03f, snowColor, 0.032f, 1.385f, 0.43f)
            }
            // 驯鹿头目：白眼圈 + 木头色怒眉 + 红鼻子下的獠牙嘴
            2 -> {
                eyePair(1.74f, 0.44f, 0.18f, 0.065f)
                brow(1.84f, 0.41f, 0.19f, 0.12f, woodColor, 12f)
                mouth(1.38f, 0.53f, 0.16f, fangs = true)
            }
            // 北极熊：眯着的白眼 + 灰雪眉 + 露两颗尖牙的凶嘴
            3 -> {
                eyePair(1.85f, 0.45f, 0.16f, 0.06f)
                brow(1.94f, 0.42f, 0.17f, 0.11f, snowShadeColor, 13f)
                mouth(1.52f, 0.55f, 0.18f, fangs = true)
            }
            // 企鹅帮主：小圆眼 + 黑压压的斜眉（嘴就是那根橙喙）
            4 -> {
                eyePair(1.88f, 0.30f, 0.125f, 0.055f)
                brow(1.96f, 0.28f, 0.13f, 0.09f, coalColor, 18f)
            }
            // 猫头鹰：怒眉压在大眼圈上（眼圈和瞳孔在建模处已前移）
            5 -> {
                brow(2.0f, 0.34f, 0.19f, 0.12f, grayFur, 18f)
            }
            // 雪狼：金色竖瞳 + 竖起的狼眉 + 张开露獠牙的嘴
            6 -> {
                eyePair(1.74f, 0.46f, 0.16f, 0.055f, goldColor)
                brow(1.85f, 0.43f, 0.17f, 0.12f, grayFur, 16f)
                mouth(1.44f, 0.56f, 0.22f, fangs = true)
            }
            // 雪怪：红眼珠 + 黑竖瞳，嘴里的两颗獠牙往上龇
            7 -> {
                eyePair(2.06f, 0.47f, 0.16f, 0.07f, redColor, 0.53f)
                listOf(-0.09f, 0.09f).forEach { dx ->
                    cone(0.03f, 0.1f, snowColor, dx, 1.84f, 0.46f)
                }
            }
            // 冰霜巨龙：金色竖瞳 + 冰蓝斜眉 + 长嘴上的獠牙
            8 -> {
                eye(-0.15f, 2.10f, 0.72f, 0.06f, 0.77f, goldColor, slit = true)
                eye(0.15f, 2.10f, 0.72f, 0.06f, 0.77f, goldColor, slit = true)
                brow(2.19f, 0.70f, 0.16f, 0.13f, angryIce, 14f)
                mouth(1.90f, 0.90f, 0.26f, fangs = true)
            }
            // 雪人王·终：大白眼配黑瞳 + 粗煤眉 + 咧开的獠牙大口
            else -> {
                eyePair(2.66f, 0.35f, 0.15f, 0.065f)
                brow(2.76f, 0.33f, 0.16f, 0.14f, coalColor, 15f)
                mouth(2.40f, 0.38f, 0.24f, fangs = true)
            }
        }

        // 血量翻倍，打起来才有难度
        val hp = bossHpTable[index.coerceIn(0, bossHpTable.size - 1)] * 2
        boss = BossRuntime(
            root = group,
            parts = parts,
            bodyCenter = bodyC,
            bodyRadius = bodyR,
            headCenter = headC,
            headRadius = headR,
            weakCenter = weakC,
            weakRadius = weakR,
        )
        bossIndex = index
        bossHp = hp
        bossPopUntil = 0L
        // 限时：15 秒起，后面的 BOSS 每只多 1 秒，局内增益还能再加
        val timeLimit = 15 + index + session.runTimeBonus
        val now = System.nanoTime()
        bossStartNanos = now
        bossDeadline = now + timeLimit * 1_000_000_000L
        nextBossAttackAt = now + 2_500_000_000L
        session.bossTimeLeft = timeLimit
        session.bossActive = true
        session.bossMax = hp
        session.bossHp = hp
        session.bossName = bossNames[index]
        session.totalBlocks = 0
        session.knockedDown = 0
        session.roundName = "${bossNames[index]} BOSS"
        session.toast = "第 ${session.roundsPlayed} 局：${bossNames[index]} 来了！$timeLimit 秒内打倒它，${bossHints[index]}"
        roundFirstHitAt = 0L
        SoundFx.playPower()
    }

    /** 雪球砸到 BOSS：弱点 3 点（+局内弱点精通）伤害，身体/头 1 点。 */
    private fun damageBoss(damage: Int) {
        val runtime = boss ?: return
        bossHp = (bossHp - damage).coerceAtLeast(0)
        session.bossHp = bossHp
        val bossName = bossNames[bossIndex.coerceIn(0, bossNames.size - 1)]
        val charmMul = session.currentCharm?.scoreMul ?: 1
        session.addScore(3 * damage * scoreX * charmMul * session.runScorePct / 100)
        SoundFx.playHit()

        if (bossHp > 0) {
            // 挨打时压扁一下，看得出打中了
            bossPopUntil = System.nanoTime() + 120_000_000L
            runtime.parts.forEach { part ->
                part.components[TransformComponent::class.java]
                    ?.setScaleVector(Vector3(1.1f, 0.9f, 1.1f))
            }
            session.toast = if (damage > 1) "打中弱点！$bossName -$damage" else "$bossName -$damage"
            return
        }

        // 打倒：记图鉴/纪录，奖励积分，然后抽三个局内增益
        val elapsed = ((System.nanoTime() - bossStartNanos) / 1_000_000_000f).coerceAtLeast(0f)
        val roundInCycle = ((session.roundsPlayed - 1) % 50) + 1
        session.registerBossDefeat(bossIndex, elapsed, roundInCycle)
        val bonus = (80 + bossIndex * 30) * charmMul * session.runScorePct / 100
        session.addScore(bonus)
        session.toast = "恭喜打败了 $bossName！+$bonus 分（用时 ${"%.1f".format(elapsed)} 秒）"
        session.fxTitle = "BOSS 击破"
        session.fxDetail = "恭喜打败了 $bossName！按 A 进入三选一"
        fxUntilNanos = System.nanoTime() + 5_000_000_000L
        SoundFx.playCheer()
        // 每打倒一只 BOSS 换一段背景音乐：5 种曲风循环，保证每 5 关各不相同
        SoundFx.playBossMusic(bossIndex + 1)
        session.registerBossKill()
        runtime.root.destroy()
        boss = null
        bossDeadline = 0L
        // BOSS 扔出来的雪球一起清掉
        bossBalls.forEach { it.entity.destroy() }
        bossBalls.clear()
        session.bossActive = false
        session.bossHp = 0
        session.bossTimeLeft = 0
        session.bossName = ""
        // 先停在「恭喜打败」页，玩家手动确认后才进三选一
        session.bossVictory = bossName
        session.bossVictoryBonus = bonus
    }

    /** 打完 BOSS：抽三个局内增益让玩家挑一个。 */
    private fun openBuffDraft() {
        session.buffChoices = RunBuffs.all.shuffled().take(3)
        session.buffIndex = 0
        buffPending = true
        session.toast = "BOSS 奖励：摇杆左右挑一个增益，A 键拿下"
        session.fxTitle = ""
        session.fxDetail = ""
        fxUntilNanos = 0
    }

    /** 确认局内增益，然后开下一局。 */
    private fun confirmBuff() {
        if (!buffPending) return
        val choice = session.buffChoices.getOrNull(session.buffIndex) ?: return
        when (choice.id) {
            "ball" -> session.runExtraBalls += 1
            "size" -> session.runBallScale *= 1.2f
            "time" -> session.runTimeBonus += 2
            "score" -> session.runScorePct += 25
            "charge" -> session.runChargePct += 30
            "weak" -> session.runWeakBonus += 1
        }
        session.buffChoices = emptyList()
        buffPending = false
        session.toast = "拿下增益：${choice.name} —— ${choice.desc}"
        SoundFx.playPower()
        spawnRound()
    }

    /** BOSS 每帧的小动作：挨打压扁后弹回、身子轻轻晃。 */
    private fun stepBoss(now: Long) {
        val runtime = boss ?: return
        if (bossPopUntil != 0L && now > bossPopUntil) {
            bossPopUntil = 0L
            runtime.parts.forEach { part ->
                part.components[TransformComponent::class.java]
                    ?.setScaleVector(Vector3(1f, 1f, 1f))
            }
        }
        val bob = sin(now / 1_000_000_000f * 1.6f) * 0.03f
        runtime.root.components[TransformComponent::class.java]
            ?.setPosition(Vector3(0f, bob, 0f))
    }

    /** BOSS 反击：越往后的 BOSS 出球越快、越密、越多，还会换着花样砸。 */
    private fun stepBossAttack(dt: Float, now: Long) {
        val runtime = boss
        if (runtime != null && bossDeadline != 0L && now >= nextBossAttackAt) {
            val level = bossIndex.coerceIn(0, 9)
            // 速度不涨（太快根本躲不开），频率小幅加快，主要靠球数和花样加难度
            val interval = (3.1f - level * 0.08f).coerceAtLeast(2.4f)
            val speed = (3.0f + level * 0.05f).coerceAtMost(3.45f)
            val volley = 1 + level / 2
            val wide = level >= 6 && bossAttackCounter % 3 == 2
            val highLow = level >= 4 && bossAttackCounter % 4 == 3
            // 后面几只 BOSS 各有专属形态：交叉弹、大雪球
            val cross = level >= 7 && bossAttackCounter % 4 == 1
            val bigBall = level >= 9 && bossAttackCounter % 6 == 5
            bossAttackCounter++
            nextBossAttackAt = now + (interval * 1_000_000_000L).toLong()
            // 出球点放在弱点前方（弱点半径 + 0.35m），彻底离开模型，杜绝从脸里穿出来
            val from = Vector3(
                runtime.weakCenter.x,
                runtime.weakCenter.y - 0.03f,
                runtime.weakCenter.z + runtime.weakRadius + 0.35f,
            )
            val count = if (bigBall) 1 else volley
            repeat(count) { index ->
                // 多球时按扇形铺开，高级 BOSS 偶尔来一轮大范围/高低齐射
                val fan = if (count > 1) {
                    (index - (count - 1) / 2f) * (if (wide) 0.34f else 0.2f)
                } else {
                    0f
                }
                val targetX = (fan + (Random.nextFloat() - 0.5f) * 0.3f).coerceIn(-1.1f, 1.1f)
                val targetY = if (highLow) {
                    if (index % 2 == 0) 1.95f else 0.85f
                } else {
                    0.85f + Random.nextFloat() * 0.9f
                }
                val target = Vector3(targetX, targetY, 0.5f - Random.nextFloat() * 0.8f)
                // 交叉弹：从左右两侧斜着往身上砸
                val spawn = if (cross) {
                    Vector3(
                        from.x + if (index % 2 == 0) -0.55f else 0.55f,
                        from.y + 0.12f,
                        from.z - 0.15f,
                    )
                } else {
                    from
                }
                val direction = target.plus(spawn.times(-1f)).normalize()
                val radius = if (bigBall) 0.16f else 0.09f
                val ball = ModelEntity(
                    MeshResource.createSphere(radius),
                    mat(Color4(0.80f, 0.92f, 1f, 1f)),
                )
                ball.components[TransformComponent::class.java]?.setPosition(spawn)
                root?.addChild(ball)
                val ballSpeed = (speed + Random.nextFloat() * 0.3f) * if (bigBall) 0.85f else 1f
                bossBalls.add(BossBallRuntime(ball, spawn, direction.times(ballSpeed)))
            }
        }

        val playerPoint = playerHitPoint()
        val iterator = bossBalls.iterator()
        while (iterator.hasNext()) {
            val ball = iterator.next()
            ball.velocity = Vector3(ball.velocity.x, ball.velocity.y - 1.2f * dt, ball.velocity.z)
            ball.position = ball.position.plus(ball.velocity.times(dt))
            ball.age += dt
            ball.entity.components[TransformComponent::class.java]?.setPosition(ball.position)
            // 打中手算，砸到从头到脚这一整段身体也算
            val bodyHit = abs(ball.position.x) < 0.45f &&
                ball.position.z < 0.55f &&
                ball.position.z > -0.55f &&
                ball.position.y > 0.05f &&
                ball.position.y < 2.05f
            val hitPlayer = ball.age > 0.2f && (dist(ball.position, playerPoint) < 0.34f || bodyHit)
            if (hitPlayer) {
                if (bossDeadline != 0L) bossDeadline -= 1_500_000_000L
                val name = bossNames[bossIndex.coerceIn(0, bossNames.size - 1)]
                session.toast = "被 $name 的雪球砸中！倒计时 -1.5 秒"
                SoundFx.playHit()
            }
            // 砸到桌面/地面就碎掉，按球半径算，不会穿进桌面或地面里
            val hitTable = ball.position.y - 0.09f < tableTop + 0.02f &&
                kotlin.math.abs(ball.position.x) < 1.25f &&
                ball.position.z < tableZ + 0.5f &&
                ball.position.z > tableZ - 0.5f
            val hitGround = ball.position.y - 0.09f < groundTop + 0.02f
            if (hitPlayer || hitTable || hitGround || ball.age > 4.5f) {
                ball.entity.destroy()
                iterator.remove()
            }
        }
    }

    /** 玩家大概位置：拿最近的手/手柄位置当身体参照，都没有就退回原点胸口高度。 */
    private fun playerHitPoint(): Vector3 {
        val now = System.nanoTime()
        val raw = if (gesturePosition != null && now - gestureAt < 250_000_000L) {
            gesturePosition
        } else {
            controllerPosition
        }
        val scene = raw?.let { worldToScene(it) }
        return if (scene != null && scene.y > 0.6f) scene else Vector3(0f, 1.4f, 0f)
    }

    /** BOSS 限时倒计时：到点没打倒就失败。 */
    private fun stepBossTimer(now: Long) {
        if (boss == null || bossDeadline == 0L) return
        val left = (bossDeadline - now) / 1_000_000_000f
        val seconds = ceil(left).toInt().coerceAtLeast(0)
        if (seconds != session.bossTimeLeft) session.bossTimeLeft = seconds
        if (left <= 0f) failRun()
    }

    /** 限时到：亮失败界面，等玩家一键重开。 */
    private fun failRun() {
        if (session.gameOver) return
        session.gameOver = true
        // 必须等玩家先松手再按，避免上一动作直接把手动重开带过去
        failArmed = false
        session.bossTimeLeft = 0
        bossDeadline = 0L
        pendingPowerUp = null
        powerUpLeft = 0
        scoreX = 1
        session.powerUp = ""
        session.toast = "时间到！${session.bossName} 没倒，这局败了"
        session.fxTitle = "挑战失败"
        session.fxDetail = "先松开手/扳机，再按 A（或扣扳机、捏一下）从第 1 局重开"
        fxUntilNanos = System.nanoTime() + 8_000_000_000L
        SoundFx.playHit()
    }

    /** 失败重开：清场、局数归零、保留积分与装备。 */
    private fun restartRun() {
        if (!session.gameOver) return
        boss?.root?.destroy()
        boss = null
        blocks.forEach { it.entity.destroy() }
        blocks.clear()
        flying.forEach { it.entity.destroy() }
        flying.clear()
        bossBalls.forEach { it.entity.destroy() }
        bossBalls.clear()
        handBall?.destroy()
        handBall = null
        bossDeadline = 0L
        bossHp = 0
        bossIndex = 0
        buffPending = false
        failArmed = false
        roundCleared = false
        roundResetAt = 0L
        roundFirstHitAt = 0L
        shrinkRestoreAt = 0L
        bigGloveRestoreAt = 0L
        scoreCarry = 0f
        session.gameOver = false
        session.resetRun()
        applyGloveScale()
        spawnRound()
        session.toast = "重头再来！积分 ${session.score} 分，装备都还在"
    }

    /** 把追踪器坐标系的点换算到场景根节点空间。 */
    private fun worldToScene(position: Vector3): Vector3 =
        root?.convertPositionFrom(position, null) ?: position

    private fun pickPraise(): String = PRAISES.random()

    private class Snowflake(
        val entity: Entity,
        var position: Vector3,
        val speed: Float,
    )

    private data class ShopTarget(
        val id: String,
        val entity: Entity,
        val position: Vector3,
        val half: Vector3,
        var lastHitAt: Long = 0L,
    )

    private data class BlockRuntime(
        val entity: Entity,
        var position: Vector3,
        var half: Vector3,
        val baseHalf: Vector3,
        val powerUp: PowerUp? = null,
        var velocity: Vector3 = Vector3.ZERO,
        var angular: Vector3 = Vector3.ZERO,
        var tiltX: Float = 0f,
        var tiltZ: Float = 0f,
        var hit: Boolean = false,
        var fallen: Boolean = false,
    )

    private class SnowballRuntime(
        val entity: Entity,
        var position: Vector3,
        var velocity: Vector3,
        val hitRadius: Float = 0.06f,
        var age: Float = 0f,
        /** 视觉半径：碰到地面/桌面时按整个球体贴住再消失，不会扎进地里。 */
        val visualRadius: Float = 0.042f,
    )

    /** BOSS 扔出来的雪球。 */
    private class BossBallRuntime(
        val entity: Entity,
        var position: Vector3,
        var velocity: Vector3,
        var age: Float = 0f,
    )

    private companion object {
        val PRAISES = listOf("贼准！", "整挺好！", "嘎嘎准！", "老铁稳！", "这球有劲儿！")
    }
}
