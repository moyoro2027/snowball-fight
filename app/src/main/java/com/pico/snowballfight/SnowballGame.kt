package com.pico.snowballfight

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.controller.ControllerActionData
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.panelSize
import com.pico.snowballfight.game.Badges
import com.pico.snowballfight.game.BossRoster
import com.pico.snowballfight.game.CharmSkin
import com.pico.snowballfight.game.GameSession
import com.pico.snowballfight.game.ShopCatalog
import com.pico.snowballfight.game.SoundFx
import com.pico.snowballfight.scene.SnowballEngine
import kotlin.math.sqrt

/**
 * Stage 有可能重复组合出两份内容，这里用进程级单例兜住，
 * 否则会出现两套场景叠在一起、积木数量和造型名对不上。
 */
private object GameHolder {
    var session: GameSession? = null
    var engine: SnowballEngine? = null
}

/**
 * 东北打雪仗：团雪球、投掷、砸倒积木，积分在商店换雪球和手套。
 */
@Composable
fun SnowballGame() {
    val context = LocalContext.current
    val session = remember {
        GameHolder.session ?: GameSession(context).also { GameHolder.session = it }
    }
    val engine = remember {
        GameHolder.engine ?: SnowballEngine(session).also { GameHolder.engine = it }
    }

    // 手柄追踪：位姿给场景里的雪球，扳机按下/松开来团雪球与投掷。
    // 注意：动作回调在 SDK 的工作线程上，实体操作必须切回主线程。
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val provider = remember { ControllerTrackingProvider() }
    DisposableEffect(provider) {
        provider.start()
        val listener = object : ControllerTrackingProvider.ControllerActionListener {
            override fun onControllerAction(data: ControllerActionData) {
                val right = data.right
                val left = data.left
                val action = right ?: left ?: return
                val pressed = action.triggerPressed
                val a = action.aButtonPressed
                val b = action.bButtonPressed
                val stick = action.thumbstickPressed
                val grip = action.gripPressed || (left?.gripPressed == true)
                // 左摇杆走位、右摇杆转身；只剩一只手柄时就都当左手用
                val moveStick = left ?: right
                val moveX = moveStick.thumbstickValue.x
                val moveY = moveStick.thumbstickValue.y
                val turn = if (left != null) (right?.thumbstickValue?.x ?: 0f) else 0f
                mainHandler.post {
                    engine.setTrigger(pressed)
                    engine.setControllerButtons(
                        a = a,
                        b = b,
                        stick = stick,
                        thumbX = moveX,
                        thumbY = moveY,
                        grip = grip,
                        turn = turn,
                    )
                }
            }
        }
        provider.addControllerActionListener(listener)
        onDispose {
            provider.removeControllerActionListener(listener)
            provider.stop()
        }
    }
    LaunchedEffect(provider) {
        provider.dataFlow.collect { data ->
            val pose = data.right ?: data.left
            engine.updateControllerHand(pose?.position, pose?.rotation)
        }
    }

    // 裸手手势：PICO Space Pro 不拿手柄也能玩。
    // 捏合（PINCH）算抓住雪团，张手那一下按手速把雪球甩出去。
    val handProvider = remember { HandTrackingProvider() }
    // 手势需要运行时权限：没授权时 SDK 直接报 WITHOUT_PERMISSION，且不会自己恢复
    val activity = context as? android.app.Activity
    LaunchedEffect(Unit) {
        if (activity != null) {
            val granted = activity.checkSelfPermission(HAND_PERMISSION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) {
                activity.requestPermissions(arrayOf(HAND_PERMISSION), 1001)
                kotlinx.coroutines.delay(2500)
            }
        }
        runCatching { handProvider.stop() }
        val result = runCatching { handProvider.start() }
        val support = runCatching { handProvider.supportState }.getOrNull()
        session.handState = "start=${result.getOrNull()} support=$support"
        android.util.Log.i("snowball", "hand init -> ${session.handState}")
    }
    DisposableEffect(handProvider) {
        onDispose { runCatching { handProvider.stop() } }
    }
    LaunchedEffect(handProvider) {
        var loggedState: Int = -1
        handProvider.dataFlow.collect { data ->
            // 手势没反应时看这条日志：0=没有数据，1=只有左手，2=只有右手，3=双手都有
            val state = (if (data.left != null) 1 else 0) or (if (data.right != null) 2 else 0)
            if (state != loggedState) {
                loggedState = state
                android.util.Log.i("snowball", "hand data state=$state")
            }
            val pose = data.right ?: data.left
            val pinch = data.rightPinch ?: data.leftPinch
            if (pose == null) {
                engine.updateGesture(null, null, 0f, false)
                return@collect
            }
            val palm = runCatching { pose.joint(HandJoint.Index.PALM).position }.getOrNull()
            val indexTip = runCatching { pose.joint(HandJoint.Index.INDEX_TIP).position }.getOrNull()
            val forward = if (palm != null && indexTip != null) {
                val delta = indexTip.plus(palm.times(-1f))
                val length = sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z)
                if (length > 0.005f) delta.times(1f / length) else null
            } else {
                null
            }
            engine.updateGesture(palm, forward, pinch?.pinchValue ?: 0f, pinch?.isReady == true)
        }
    }

    // SpatialView 的 update 只在重组时回调，逐帧逻辑用 withFrameNanos 自己驱动。
    LaunchedEffect(engine) {
        while (true) {
            withFrameNanos { engine.frame() }
        }
    }

    val hudSize = panelSize(660.dp, 700.dp)
    val fxSize = panelSize(430.dp, 300.dp)
    val secretSize = panelSize(420.dp, 300.dp)

    // 背景音乐 + 音效
    LaunchedEffect(Unit) { SoundFx.init() }

    PicoTheme {
        SpatialView(
            modifier = Modifier.fillMaxSize(),
            initial = { content, attachments ->
                engine.attach(content)
                attachments.entity(HUD_PANEL_ID)?.let { panel ->
                    panel.components[TransformComponent::class.java]
                        ?.setPosition(Vector3(-0.32f, 1.5f, -0.95f))
                    content.addEntity(panel)
                    engine.attachHudPanel(panel)
                    // 商店页复用这一块面板（只做内容切换），单独面板在头显里显示不稳
                    engine.attachShopPanel(null)
                }
                attachments.entity(FX_PANEL_ID)?.let { panel ->
                    // 特效提示挪到积木桌方向，稍微靠中，右侧视野也看得到
                    panel.components[TransformComponent::class.java]
                        ?.setPosition(Vector3(0.26f, 1.54f, -1.75f))
                    content.addEntity(panel)
                }
                attachments.entity(SECRET_PANEL_ID)?.let { panel ->
                    // 挂在左侧展板上，引擎每帧跟着场景旋转平移同步位置
                    panel.components[TransformComponent::class.java]
                        ?.setPosition(Vector3(-1.72f, 1.55f, -1.29f))
                    content.addEntity(panel)
                    engine.attachSecretPanel(panel)
                }
            },
            attachments = {
                AttachmentPanel(
                    id = HUD_PANEL_ID,
                    size = hudSize,
                    alignment = AttachmentPanelComponent.Alignment.CENTER,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (session.gameOver) {
                            GameOverPage(session = session)
                        } else if (session.secretReward) {
                            SecretFoundPage(session = session)
                        } else if (session.bossVictory.isNotEmpty()) {
                            BossVictoryPage(session = session)
                        } else if (session.buffChoices.isNotEmpty()) {
                            BuffDraftPage(session = session)
                        } else if (session.shopOpen) {
                            ShopPage(session = session)
                        } else {
                            HudPanel(
                                session = session,
                                mrMode = session.mrMode,
                                onToggleMode = { engine.setMrMode(!session.mrMode) },
                            )
                        }
                    }
                }
                AttachmentPanel(
                    id = FX_PANEL_ID,
                    size = fxSize,
                    alignment = AttachmentPanelComponent.Alignment.CENTER,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        FxPanel(session = session)
                    }
                }
                AttachmentPanel(
                    id = SECRET_PANEL_ID,
                    size = secretSize,
                    alignment = AttachmentPanelComponent.Alignment.CENTER,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        SecretBoardPanel(session = session)
                    }
                }
            },
        )
    }
}

private const val HUD_PANEL_ID = "hud"
private const val FX_PANEL_ID = "fx"
private const val SECRET_PANEL_ID = "secret"

/** 左侧展板上的「隐藏神器进度」。 */
@Composable
private fun SecretBoardPanel(session: GameSession) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF22C2118), RoundedCornerShape(12.dp))
            .border(2.dp, Color(0xFFFFC85A), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text = "隐藏神器进度", fontSize = 20.sp, color = Color(0xFFFFD866))
        Text(
            text = "${session.secretCount}/10",
            fontSize = 32.sp,
            color = Color.White,
        )
        Text(
            text = "★".repeat(session.secretCount) + "☆".repeat(10 - session.secretCount),
            fontSize = 18.sp,
            color = Color(0xFFFFC85A),
        )
        Text(
            text = if (session.owns("charm_secret")) {
                "雪神的秘宝已到手！"
            } else {
                "打中远处的秘密点，亮一颗星"
            },
            fontSize = 12.sp,
            color = Color(0xFFB9C6D6),
        )
    }
}

/** PICO 系统里登记的手势识别权限。 */
private const val HAND_PERMISSION = "com.picovr.permission.HAND_TRACKING"

@Composable
private fun HudPanel(session: GameSession, mrMode: Boolean, onToggleMode: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xF0101A2A))
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(text = "东北雪仗王（圣诞系列）", fontSize = 24.sp, color = Color.White)
        Spacer(modifier = Modifier.padding(top = 4.dp))
        Text(text = "积分：${session.score}", fontSize = 21.sp, color = Color(0xFFFFD866))
        Text(
            text = "第 ${((session.roundsPlayed - 1) % 50) + 1}/50 局（每 5 局一只 BOSS）",
            fontSize = 15.sp,
            color = Color(0xFF9FB3CC),
        )
        Text(
            text = "本局积木：${session.knockedDown}/${session.totalBlocks}",
            fontSize = 17.sp,
            color = Color(0xFFBFD6FF),
        )
        if (session.weatherName.isNotEmpty()) {
            Text(text = "天气：${session.weatherName}", fontSize = 15.sp, color = Color(0xFFC9E8FF))
        }
        if (session.bossActive) {
            Text(
                text = "限时剩余 ${session.bossTimeLeft} 秒",
                fontSize = 21.sp,
                color = if (session.bossTimeLeft <= 5) Color(0xFFFF6B6B) else Color(0xFFFFD866),
            )
            Text(
                text = "${session.bossName} HP",
                fontSize = 16.sp,
                color = Color(0xFFFFA0A0),
            )
            Text(
                text = "${hpBar(session.bossHp, session.bossMax)} ${session.bossHp}/${session.bossMax}",
                fontSize = 18.sp,
                color = Color(0xFF8FE0FF),
            )
        }
        if (session.roundName.isNotEmpty()) {
            Text(text = "造型：${session.roundName}", fontSize = 15.sp, color = Color(0xFFB8E0FF))
        }
        if (session.currentCharm != null) {
            Text(
                text = "神器：${session.currentCharm?.name}",
                fontSize = 15.sp,
                color = Color(0xFFFFC46B),
            )
        }
        val runBuffText = buildRunBuffText(session)
        if (runBuffText.isNotEmpty()) {
            Text(text = "本轮增益：$runBuffText", fontSize = 14.sp, color = Color(0xFFB6E3FF))
        }
        Text(
            text = "隐藏神器进度：${session.secretCount}/10（左边展板）",
            fontSize = 14.sp,
            color = Color(0xFFFFE09A),
        )
        if (session.powerUp.isNotEmpty()) {
            Text(text = "下次攻击：${session.powerUp}", fontSize = 16.sp, color = Color(0xFFFFB86B))
        }
        Text(text = session.toast, fontSize = 17.sp, color = Color(0xFF9FE8C0))
        Spacer(modifier = Modifier.padding(top = 6.dp))
        Text(
            text = "按住扳机 / 捏住手指团雪球，甩手松开来投",
            fontSize = 14.sp,
            color = Color(0xFF9FB3CC),
        )
        Text(
            text = "B 键开关装备铺（含神器与成就），A 买下或戴上",
            fontSize = 14.sp,
            color = Color(0xFF9FB3CC),
        )
        Text(
            text = "商店里：摇杆上下左右挑，A 买下或戴上，B 收起",
            fontSize = 14.sp,
            color = Color(0xFF9FB3CC),
        )
        Text(
            text = "左摇杆走位，转身用头/身体转",
            fontSize = 14.sp,
            color = Color(0xFF9FB3CC),
        )
        Text(text = "摇杆按下去 = 切换 全景 / MR", fontSize = 14.sp, color = Color(0xFF9FB3CC))
        Spacer(modifier = Modifier.padding(top = 10.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(if (mrMode) Color(0xFF2C7A57) else Color(0xFF2B3A55))
                .clickable(onClick = onToggleMode)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            Text(
                text = if (mrMode) "当前：MR 模式（摇杆按下回全景）" else "当前：全景模式（摇杆按下切 MR）",
                fontSize = 15.sp,
                color = Color.White,
            )
        }
    }
}

/** 打完 BOSS 的三选一局内增益。 */
@Composable
private fun BuffDraftPage(session: GameSession) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xF00F2233))
            .padding(horizontal = 26.dp, vertical = 18.dp),
    ) {
        Text(text = "BOSS 奖励 · 三选一", fontSize = 30.sp, color = Color(0xFFFFD866))
        Text(
            text = "挑一个本轮都生效的增益，失败就清空",
            fontSize = 15.sp,
            color = Color(0xFF9FB3CC),
        )
        Spacer(modifier = Modifier.height(12.dp))
        session.buffChoices.forEachIndexed { index, buff ->
            val selected = index == session.buffIndex
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) Color(0xFF2E4A6E) else Color(0x33203044))
                    .border(
                        width = if (selected) 2.dp else 1.dp,
                        color = if (selected) Color(0xFFFFE07A) else Color(0x224A5C78),
                        shape = RoundedCornerShape(14.dp),
                    )
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (selected) "▶ ${buff.name}" else buff.name,
                        fontSize = 20.sp,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    Text(text = "${index + 1}/3", fontSize = 13.sp, color = Color(0xFF9FB3CC))
                }
                Text(text = buff.desc, fontSize = 14.sp, color = Color(0xFFB8D8FF))
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "摇杆左右挑，A 键 / 扣扳机 / 捏一下手指 确认",
            fontSize = 17.sp,
            color = Color(0xFF9FE8C0),
        )
    }
}

/** 血条：12 格方块，按比例填充。 */
private fun hpBar(hp: Int, maxHp: Int): String {
    val cells = 12
    val filled = if (maxHp <= 0) 0 else (hp * cells / maxHp).coerceIn(0, cells)
    return "█".repeat(filled) + "░".repeat(cells - filled)
}

/** 本轮增益摘要，HUD 一行显示。 */
private fun buildRunBuffText(session: GameSession): String {
    val parts = mutableListOf<String>()
    if (session.runExtraBalls > 0) parts.add("多${session.runExtraBalls}颗球")
    if (session.runBallScale > 1f) parts.add("雪球${"%.1f".format(session.runBallScale)}倍")
    if (session.runTimeBonus > 0) parts.add("限时+${session.runTimeBonus}秒")
    if (session.runScorePct > 100) parts.add("积分${session.runScorePct}%")
    if (session.runChargePct > 0) parts.add("团球+${session.runChargePct}%")
    if (session.runWeakBonus > 0) parts.add("弱点+${session.runWeakBonus}")
    return parts.joinToString(" / ")
}

/** 失败界面：限时内没打倒 BOSS，按 A / 扳机 / 捏合重开。 */
@Composable
private fun GameOverPage(session: GameSession) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xF0300F12))
            .padding(horizontal = 26.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = "挑战失败", fontSize = 36.sp, color = Color(0xFFFF6B6B))
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "15 秒内没打倒 ${session.bossName}",
            fontSize = 20.sp,
            color = Color.White,
        )
        Text(
            text = "止步第 ${((session.roundsPlayed - 1) % 50) + 1}/50 局",
            fontSize = 16.sp,
            color = Color(0xFFBFC8D8),
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(text = "积分：${session.score}", fontSize = 24.sp, color = Color(0xFFFFD866))
        Text(
            text = "成就徽章：${session.badges.size}/${Badges.all.size}",
            fontSize = 16.sp,
            color = Color(0xFF9FD8FF),
        )
        if (session.currentCharm != null) {
            Text(
                text = "神器：${session.currentCharm?.name}",
                fontSize = 15.sp,
                color = Color(0xFFFFC46B),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "先松开手，再按 A / 扣扳机 / 捏一下 重新开始",
            fontSize = 18.sp,
            color = Color(0xFF9FE8C0),
        )
        Text(
            text = "重开从第 1 局算起，积分和装备全部保留",
            fontSize = 14.sp,
            color = Color(0xFF9FB3CC),
        )
    }
}

@Composable
private fun BossVictoryPage(session: GameSession) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xF01A2A14))
            .padding(horizontal = 26.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text = "恭喜打败了", fontSize = 24.sp, color = Color(0xFFBFF2C6))
        Text(text = session.bossVictory, fontSize = 40.sp, color = Color(0xFFFFD866))
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = "+${session.bossVictoryBonus} 分", fontSize = 26.sp, color = Color.White)
        Text(
            text = "当前积分：${session.score}",
            fontSize = 18.sp,
            color = Color(0xFFCFE3FF),
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "按 A / 扣扳机 / 捏一下 继续（挑选一个局内增益）",
            fontSize = 18.sp,
            color = Color(0xFF9FE8C0),
        )
    }
}

/** 砸中隐藏点后的碎片提示：告诉玩家差几片、终极武器是什么，必须手动关闭。 */
@Composable
private fun SecretFoundPage(session: GameSession) {
    val found = session.secretRewardIndex
    val left = (10 - found).coerceAtLeast(0)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xF03A2A05))
            .border(3.dp, Color(0xFFFFD866), RoundedCornerShape(26.dp))
            .padding(horizontal = 26.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text = "★ 稀有发现 ★", fontSize = 22.sp, color = Color(0xFFFFB84D))
        Text(text = "恭喜得到神器碎片！", fontSize = 42.sp, color = Color(0xFFFFD866))
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = "碎片进度：$found / 10", fontSize = 40.sp, color = Color.White)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = if (left > 0) {
                "再集齐 $left 个碎片，就能打开「雪王的宝藏」，领取终极神器「雪神的秘宝」"
            } else {
                "碎片已集齐！「雪王的宝藏」已打开，终极神器「雪神的秘宝」已到手并自动戴上"
            },
            fontSize = 20.sp,
            color = Color(0xFFFFE9A8),
        )
        Text(
            text = "提示：有的碎片藏在完全看不见的地方，多看看树尖、屋顶和云里",
            fontSize = 16.sp,
            color = Color(0xFFCFE3FF),
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "按 A / 扣扳机 / 捏一下 关闭并继续（不会自动关闭）",
            fontSize = 18.sp,
            color = Color(0xFF9FE8C0),
        )
    }
}

@Composable
private fun ShopPage(session: GameSession) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xF0141C2E))
            .padding(horizontal = 24.dp, vertical = 14.dp),
    ) {
        Text(text = "雪具装备铺", fontSize = 28.sp, color = Color.White)
        Text(text = "余额：${session.score} 分", fontSize = 19.sp, color = Color(0xFFFFD866))
        Spacer(modifier = Modifier.height(6.dp))
        // 雪球和手套并排两列，给下面的神器腾地方
        Row(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "雪球", fontSize = 15.sp, color = Color(0xFF7FE3B0))
                ShopCatalog.snowballs.forEach { skin ->
                    ShopRow(
                        name = skin.name,
                        price = skin.price,
                        swatch = snowballSwatch(skin.id),
                        selected = session.shopHighlight == skin.id,
                        equipped = session.ownedSnowball == skin.id,
                        owned = session.owns(skin.id),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "手套", fontSize = 15.sp, color = Color(0xFF7FE3B0))
                ShopCatalog.gloves.forEach { glove ->
                    ShopRow(
                        name = glove.name,
                        price = glove.price,
                        swatch = gloveSwatch(glove.id),
                        selected = session.shopHighlight == glove.id,
                        equipped = session.ownedGlove == glove.id,
                        owned = session.owns(glove.id),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "神器（常驻特效，越狠越贵）", fontSize = 15.sp, color = Color(0xFFFFB86B))
        // 10 件神器两列排，5 行放得下
        ShopCatalog.charms.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth()) {
                CharmRow(
                    charm = pair[0],
                    selected = session.shopHighlight == pair[0].id,
                    equipped = session.ownedCharm == pair[0].id,
                    owned = session.owns(pair[0].id),
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(10.dp))
                if (pair.size > 1) {
                    CharmRow(
                        charm = pair[1],
                        selected = session.shopHighlight == pair[1].id,
                        equipped = session.ownedCharm == pair[1].id,
                        owned = session.owns(pair[1].id),
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "隐藏神器进度：${session.secretCount}/10" +
                if (session.owns("charm_secret")) "（秘宝已到手）" else "（左边展板亮灯）",
            fontSize = 11.sp,
            color = Color(0xFFFFE09A),
        )
        Text(
            text = "BOSS 图鉴 ${session.bossDex.size}/${BossRoster.names.size}：" +
                BossRoster.names.mapIndexed { index, name ->
                    if (session.bossDex.contains("b$index")) "★$name" else "☆$name"
                }.joinToString(" "),
            fontSize = 11.sp,
            color = Color(0xFFFFC46B),
        )
        Text(
            text = "最高纪录：第 ${session.bestRound}/50 局" +
                if (session.bestKillSeconds > 0f) {
                    "｜最快击杀 ${"%.1f".format(session.bestKillSeconds)} 秒"
                } else {
                    ""
                },
            fontSize = 11.sp,
            color = Color(0xFF9FD8FF),
        )
        Text(
            text = "成就 ${session.badges.size}/${Badges.all.size}：" +
                Badges.all.joinToString("  ") { badge ->
                    if (session.badges.contains(badge.id)) "★${badge.name}" else "☆${badge.name}"
                },
            fontSize = 12.sp,
            color = Color(0xFF9FD8FF),
        )
        Text(
            text = "摇杆上下左右挑，A 买下或戴上，B 收起商店",
            fontSize = 13.sp,
            color = Color(0xFF9FB3CC),
        )
    }
}

/** 神器一格：名字 + 价格 + 特效说明。 */
@Composable
private fun CharmRow(
    charm: CharmSkin,
    selected: Boolean,
    equipped: Boolean,
    owned: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0xFF2E4A6E) else Color(0x33203044))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Color(0xFFFFE07A) else Color(0x224A5C78),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = charm.name, fontSize = 14.sp, color = Color.White, modifier = Modifier.weight(1f))
            if (equipped) {
                Text(text = "佩戴中", fontSize = 11.sp, color = Color(0xFF9FE8C0))
            } else if (owned) {
                Text(text = "已解锁", fontSize = 11.sp, color = Color(0xFF9FE8C0))
            } else if (charm.secret) {
                Text(text = "秘密解锁", fontSize = 11.sp, color = Color(0xFFFFC46B))
            } else {
                Text(text = "${charm.price}分", fontSize = 12.sp, color = Color(0xFFFFD866))
            }
        }
        Text(text = charm.desc, fontSize = 11.sp, color = Color(0xFFB8D8FF))
    }
}

@Composable
private fun ShopRow(
    name: String,
    price: Int,
    swatch: Color,
    selected: Boolean,
    equipped: Boolean,
    owned: Boolean,
) {
    val suffix = when {
        equipped -> "佩戴中"
        owned -> "已解锁"
        else -> ""
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0xFF2E4A6E) else Color(0x33203044))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Color(0xFFFFE07A) else Color(0x224A5C78),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(swatch),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(text = name, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
        Text(
            text = if (price == 0) "自带" else "$price 分",
            fontSize = 14.sp,
            color = Color(0xFFFFD866),
        )
        if (suffix.isNotEmpty()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = suffix, fontSize = 13.sp, color = Color(0xFF9FE8C0))
        }
    }
}

private fun snowballSwatch(id: String): Color = when (id) {
    "snow_ice" -> Color(0xFF8CD9FF)
    "snow_rainbow" -> Color(0xFFFFB8F2)
    "snow_star" -> Color(0xFFFFE39B)
    else -> Color(0xFFF4F8FF)
}

private fun gloveSwatch(id: String): Color = when (id) {
    "glove_fleece" -> Color(0xFFF29B4C)
    "glove_iron" -> Color(0xFF8C94A8)
    "glove_bear" -> Color(0xFF734D33)
    else -> Color(0xFFDB3A42)
}

/** 右侧特效提示：触发了什么、有什么效果（4 秒后自动收起）。 */
@Composable
private fun FxPanel(session: GameSession) {
    if (session.fxTitle.isEmpty()) return
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xF03A1E08))
            .border(3.dp, Color(0xFFFFA83C), RoundedCornerShape(20.dp))
            .padding(horizontal = 22.dp, vertical = 18.dp),
    ) {
        Text(text = session.fxTitle, fontSize = 22.sp, color = Color(0xFFFFC46B))
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = session.fxDetail, fontSize = 21.sp, color = Color.White)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = "接下来 3 次攻击有效，3 球后复原", fontSize = 15.sp, color = Color(0xFFFFD9A6))
    }
}

/** 商品状态后缀：佩戴中 / 已解锁 / 空。 */
private fun stateSuffix(session: GameSession, id: String, equippedId: String): String = when {
    equippedId == id -> "（佩戴中）"
    session.owns(id) -> "（已解锁）"
    else -> ""
}

private fun itemColor(session: GameSession, id: String): Color = when {
    session.shopHighlight == id -> Color(0xFFFFE07A)
    session.owns(id) -> Color(0xFFB9E8FF)
    else -> Color(0xFF8FB4E0)
}
