package com.pico.snowballfight.game

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.math.Color4

/** 雪球皮肤：只影响外观颜色。 */
data class SnowballSkin(
    val id: String,
    val name: String,
    val price: Int,
    val color: Color4,
)

/** 手套皮肤：影响投掷手感（蓄力速度 / 出手速度加成）。 */
data class GloveSkin(
    val id: String,
    val name: String,
    val price: Int,
    val throwBonus: Float,
    val chargeBonus: Float,
)

/** 神器：戴着就一直生效，自带一种或多种特效，带得越多越贵。 */
data class CharmSkin(
    val id: String,
    val name: String,
    val price: Int,
    val desc: String,
    val scoreMul: Int = 1,
    val ballScale: Float = 1f,
    val extraBalls: Int = 0,
    val gloveScale: Float = 1f,
    /** 秘密神器：只能靠找齐地图上的秘密点解锁，商店里买不到。 */
    val secret: Boolean = false,
)

/** 成就徽章定义。 */
data class Badge(
    val id: String,
    val name: String,
    val hint: String,
)

object Badges {
    val all = listOf(
        Badge("first_blood", "初出茅庐", "砸倒第一块积木"),
        Badge("multi5", "一球五块", "一球同时砸倒 5 块以上"),
        Badge("clear10", "拆台专业户", "累计全倒 10 局"),
        Badge("boss1", "雪人王克星", "干掉一只雪人王"),
        Badge("score1000", "千分雪仗王", "累计积分攒到 1000"),
        Badge("secret10", "雪原探秘者", "找齐 10 个秘密点"),
    )
}

/** 局内临时增益：打完 BOSS 三选一，失败就清空。 */
data class RunBuff(val id: String, val name: String, val desc: String)

object RunBuffs {
    val all = listOf(
        RunBuff("ball", "多一颗球", "每次出手多飞一颗雪球"),
        RunBuff("size", "雪球更大", "雪球体积再大 20%"),
        RunBuff("time", "多两秒", "BOSS 限时 +2 秒"),
        RunBuff("score", "积分增益", "所有积分 +25%"),
        RunBuff("charge", "团得更快", "团雪球速度快 30%"),
        RunBuff("weak", "弱点精通", "打弱点伤害 +1"),
    )
}

/** 10 只 BOSS 的名单和弱点提示，顺序和关卡一致。 */
object BossRoster {
    val names = listOf(
        "雪人王", "雪兔大王", "驯鹿头目", "北极熊", "企鹅帮主",
        "猫头鹰", "雪狼", "雪怪", "冰霜巨龙", "雪人王·终",
    )
    val hints = listOf(
        "打胡萝卜鼻子，一球顶三球",
        "瞄准粉鼻子打，鼻子最脆",
        "红鼻子是弱点，往那砸",
        "朝黑鼻头招呼，伤害翻三倍",
        "橙色的嘴是弱点",
        "打它的橙嘴最疼",
        "鼻尖是软肋",
        "冰鼻子好打",
        "打嘴前的冰晶",
        "终极大雪人，鼻子照打",
    )
}

object ShopCatalog {
    val snowballs = listOf(
        SnowballSkin("snow_classic", "经典雪球", 0, Color4(0.96f, 0.98f, 1f, 1f)),
        SnowballSkin("snow_ice", "冰碴子雪球", 60, Color4(0.55f, 0.85f, 1f, 1f)),
        SnowballSkin("snow_rainbow", "彩虹雪球", 160, Color4(1f, 0.72f, 0.95f, 1f)),
        SnowballSkin("snow_star", "星光雪球", 400, Color4(1f, 0.92f, 0.55f, 1f)),
    )

    val gloves = listOf(
        GloveSkin("glove_cotton", "棉手巴掌", 0, 0f, 0f),
        GloveSkin("glove_fleece", "加绒手套", 90, 1.5f, 0.25f),
        GloveSkin("glove_iron", "老铁手套", 240, 3f, 0.6f),
        GloveSkin("glove_bear", "熊掌手套", 380, 2.2f, 0.45f),
    )

    /** 神器：高价、常驻特效，多特效叠加更贵。 */
    val charms = listOf(
        CharmSkin(
            "charm_hat", "雪人王的礼帽", 500,
            "雪球变大 1.8 倍", ballScale = 1.8f,
        ),
        CharmSkin(
            "charm_forge", "冰霜锻造锤", 800,
            "雪球变大 2.5 倍，出手更沉", ballScale = 2.5f,
        ),
        CharmSkin(
            "charm_bell", "驯鹿雪铃", 1200,
            "一次甩三颗 + 积分翻倍", scoreMul = 2, extraBalls = 2,
        ),
        CharmSkin(
            "charm_giant", "巨型雪球头", 1500,
            "雪球直接大 5 倍，一球扫一片", ballScale = 5f,
        ),
        CharmSkin(
            "charm_glove", "雪怪大手", 1800,
            "手套放大 5 倍，一次三颗", extraBalls = 2, gloveScale = 5f,
        ),
        CharmSkin(
            "charm_blizzard", "暴风雪号角", 2200,
            "一次甩七颗，铺满整张桌子", extraBalls = 6,
        ),
        CharmSkin(
            "charm_star", "北极星冠", 2600,
            "积分三倍，冲分神器", scoreMul = 3,
        ),
        CharmSkin(
            "charm_aurora", "极光权杖", 3000,
            "雪球 2.4 倍 + 一次五颗 + 双倍积分", scoreMul = 2, ballScale = 2.4f, extraBalls = 4,
        ),
        CharmSkin(
            "charm_behemoth", "雪原巨兽爪", 3800,
            "5 倍大雪球 + 一次五颗 + 双倍积分",
            scoreMul = 2, ballScale = 5f, extraBalls = 4,
        ),
        CharmSkin(
            "charm_emperor", "雪人王王冠", 5000,
            "5 倍积雪球 + 七颗齐发 + 三倍积分 + 5 倍大手套",
            scoreMul = 3, ballScale = 5f, extraBalls = 6, gloveScale = 5f,
        ),
        CharmSkin(
            "charm_secret", "雪神的秘宝", 0,
            "6 倍大雪球 + 七颗齐发 + 四倍积分 + 5 倍手套（集齐 10 个秘密点解锁）",
            scoreMul = 4, ballScale = 6f, extraBalls = 6, gloveScale = 5f, secret = true,
        ),
    )

    fun snowball(id: String): SnowballSkin = snowballs.firstOrNull { it.id == id } ?: snowballs.first()
    fun glove(id: String): GloveSkin = gloves.firstOrNull { it.id == id } ?: gloves.first()
    fun charm(id: String): CharmSkin? = charms.firstOrNull { it.id == id }
}

/**
 * 本地存档 + 局内状态。积分、已购装备、当前装备都落在 SharedPreferences 里。
 */
class GameSession(context: Context) {
    private val prefs = context.getSharedPreferences("snowball_game", Context.MODE_PRIVATE)

    var score by mutableIntStateOf(prefs.getInt(KEY_SCORE, 0))
        private set

    var ownedSnowball by mutableStateOf(prefs.getString(KEY_SNOWBALL, "snow_classic") ?: "snow_classic")
        private set
    var ownedGlove by mutableStateOf(prefs.getString(KEY_GLOVE, "glove_cotton") ?: "glove_cotton")
        private set

    /** 当前戴的神器（空字符串表示没戴）。 */
    var ownedCharm by mutableStateOf(prefs.getString(KEY_CHARM, "") ?: "")
        private set

    /** 已经打过的局数，用来判断是不是第 10 / 20 / 30 局的 BOSS 关。 */
    var roundsPlayed by mutableIntStateOf(prefs.getInt(KEY_ROUNDS, 0))
        private set

    /** BOSS 血条：雪人王在场时 HUD 会画一根血条。 */
    var bossActive by mutableStateOf(false)
    var bossHp by mutableIntStateOf(0)
    var bossMax by mutableIntStateOf(0)
    var bossName by mutableStateOf("")

    /** BOSS 限时剩余秒数，HUD 倒计时用。 */
    var bossTimeLeft by mutableIntStateOf(0)

    /** 限时内没打倒 BOSS：显示失败界面，等玩家重新开始。 */
    var gameOver by mutableStateOf(false)

    /** 打完 BOSS 的三选一：为空的表示没有在选。 */
    var buffChoices by mutableStateOf<List<RunBuff>>(emptyList())
    var buffIndex by mutableIntStateOf(0)

    /** 刚打倒的 BOSS 名字：非空时显示「恭喜打败」页，等玩家手动确认。 */
    var bossVictory by mutableStateOf("")
    var bossVictoryBonus by mutableIntStateOf(0)

    /** 砸中隐藏点后的「神器碎片」提示页，需要玩家手动关闭。 */
    var secretReward by mutableStateOf(false)
    var secretRewardIndex by mutableIntStateOf(0)

    /** 本轮跑图的临时增益，失败/重开就清空。 */
    var runExtraBalls by mutableIntStateOf(0)
    var runBallScale by mutableFloatStateOf(1f)
    var runTimeBonus by mutableIntStateOf(0)
    var runScorePct by mutableIntStateOf(100)
    var runChargePct by mutableIntStateOf(0)
    var runWeakBonus by mutableIntStateOf(0)

    /** BOSS 图鉴：已击败的 BOSS 存 "b0".."b9"。 */
    var bossDex by mutableStateOf<Set<String>>(
        prefs.getStringSet(KEY_DEX, null)?.toSet() ?: emptySet(),
    )
        private set

    /** 最高局数 / 最快击杀秒数（0 表示还没有记录）。 */
    var bestRound by mutableIntStateOf(prefs.getInt(KEY_BEST_ROUND, 0))
        private set
    var bestKillSeconds by mutableFloatStateOf(prefs.getFloat(KEY_BEST_KILL, 0f))
        private set

    /** 本局天气，HUD 上显示。 */
    var weatherName by mutableStateOf("")

    /** 已解锁的成就徽章。 */
    var badges by mutableStateOf<Set<String>>(
        prefs.getStringSet(KEY_BADGES, null)?.toSet() ?: emptySet(),
    )
        private set

    var totalKnocked by mutableIntStateOf(prefs.getInt(KEY_TOTAL_KNOCK, 0))
        private set
    var allClearCount by mutableIntStateOf(prefs.getInt(KEY_CLEARS, 0))
        private set
    var bossKills by mutableIntStateOf(prefs.getInt(KEY_BOSS, 0))
        private set

    /** 已解锁的秘密点数量（0~10），左侧展板会点亮对应数量的灯。 */
    var secretCount by mutableIntStateOf(prefs.getInt(KEY_SECRET, 0))
        private set

    /** 已触发过的积木隐藏特效次数：每 10 次开一次「雪王的宝藏」。 */
    var powerUpCount by mutableIntStateOf(prefs.getInt(KEY_POWERUPS, 0))
        private set

    private val owned: MutableSet<String> = prefs.getStringSet(KEY_OWNED, null)
        ?.toMutableSet() ?: mutableSetOf("snow_classic", "glove_cotton")

    /** HUD 上的提示语，例如“一炮全倒 +50”。 */
    var toast by mutableStateOf("")
    var knockedDown by mutableIntStateOf(0)
    var totalBlocks by mutableIntStateOf(0)

    /** 右侧特效提示：标题 + 说明，几秒后自动收起。 */
    var fxTitle by mutableStateOf("")
    var fxDetail by mutableStateOf("")

    /** 手势识别状态，HUD 上会显示，方便判断裸手有没有被追踪到。 */
    var handReady by mutableStateOf(false)

    /** 手势提供者的原始状态文本（启动结果 / 支持情况），排查用。 */
    var handState by mutableStateOf("未启动")

    /** 商店页是否打开：HUD 面板会在主界面和商店页之间切换内容。 */
    var shopOpen by mutableStateOf(false)

    /** 本局积木造型名，100 种里抽一个。 */
    var roundName by mutableStateOf("")

    /** 商店界面里高亮的商品（刚砸中的那件）。 */
    var shopHighlight by mutableStateOf("")

    /** 已经吃到、还没用掉的隐藏特效名，用掉就清空。 */
    var powerUp by mutableStateOf("")

    /** 当前是不是 MR 模式（只留飘雪、积木和小块雪地），会记住上次的选择。 */
    var mrMode by mutableStateOf(prefs.getBoolean(KEY_MR_MODE, false))
        private set

    fun setMrModeFlag(enabled: Boolean) {
        mrMode = enabled
        prefs.edit().putBoolean(KEY_MR_MODE, enabled).apply()
    }

    val currentSnowball: SnowballSkin get() = ShopCatalog.snowball(ownedSnowball)
    val currentGlove: GloveSkin get() = ShopCatalog.glove(ownedGlove)
    val currentCharm: CharmSkin? get() = ShopCatalog.charm(ownedCharm)

    /** 开新一局：局数 +1，返回新的局数（第 5、10、15… 局是 BOSS 关）。 */
    fun nextRound(): Int {
        roundsPlayed += 1
        prefs.edit().putInt(KEY_ROUNDS, roundsPlayed).apply()
        return roundsPlayed
    }

    /** 失败重开：局数归零，积分和装备都留着（肉鸽式成长）。 */
    fun resetRun() {
        roundsPlayed = 0
        prefs.edit().putInt(KEY_ROUNDS, 0).apply()
        gameOver = false
        bossActive = false
        bossHp = 0
        bossMax = 0
        bossName = ""
        bossTimeLeft = 0
        powerUp = ""
        fxTitle = ""
        fxDetail = ""
        // 局内增益随这一轮结束清空，图鉴和纪录保留
        buffChoices = emptyList()
        buffIndex = 0
        runExtraBalls = 0
        runBallScale = 1f
        runTimeBonus = 0
        runScorePct = 100
        runChargePct = 0
        runWeakBonus = 0
    }

    /** 打倒一只 BOSS：进图鉴、刷新最高局数和最快击杀。 */
    fun registerBossDefeat(index: Int, seconds: Float, roundInCycle: Int) {
        bossDex = bossDex + "b$index"
        if (roundInCycle > bestRound) bestRound = roundInCycle
        if (bestKillSeconds <= 0f || seconds < bestKillSeconds) bestKillSeconds = seconds
        prefs.edit()
            .putStringSet(KEY_DEX, bossDex)
            .putInt(KEY_BEST_ROUND, bestRound)
            .putFloat(KEY_BEST_KILL, bestKillSeconds)
            .apply()
    }

    /** 解锁成就徽章，首次解锁返回 true。 */
    fun unlockBadge(id: String): Boolean {
        if (badges.contains(id)) return false
        badges = badges + id
        prefs.edit().putStringSet(KEY_BADGES, badges).apply()
        val name = Badges.all.firstOrNull { it.id == id }?.name ?: id
        toast = "成就解锁：$name"
        return true
    }

    /** 一球砸倒的积木数：顺手统计总量和「一球五块」。 */
    fun registerBallHits(count: Int) {
        if (count <= 0) return
        totalKnocked += count
        prefs.edit().putInt(KEY_TOTAL_KNOCK, totalKnocked).apply()
        if (totalKnocked >= 1) unlockBadge("first_blood")
        if (count >= 5) unlockBadge("multi5")
    }

    /** 一局全部砸倒。 */
    fun registerAllClear() {
        allClearCount += 1
        prefs.edit().putInt(KEY_CLEARS, allClearCount).apply()
        if (allClearCount >= 10) unlockBadge("clear10")
    }

    /** 打倒一只雪人王。 */
    fun registerBossKill() {
        bossKills += 1
        prefs.edit().putInt(KEY_BOSS, bossKills).apply()
        unlockBadge("boss1")
    }

    /** 砸中一个秘密点，返回最新总数；集齐 10 个自动发秘密神器。 */
    fun registerSecretFound(): Int {
        secretCount = (secretCount + 1).coerceAtMost(10)
        prefs.edit().putInt(KEY_SECRET, secretCount).apply()
        if (secretCount >= 10) {
            unlockBadge("secret10")
            grant("charm_secret")
        }
        return secretCount
    }

    /** 触发一次隐藏特效，返回累计次数；每满 10 次算开一次「雪王的宝藏」。 */
    fun registerPowerUp(): Int {
        powerUpCount += 1
        prefs.edit().putInt(KEY_POWERUPS, powerUpCount).apply()
        return powerUpCount
    }

    /** 直接发放装备，不扣积分。 */
    fun grant(id: String) {
        if (owns(id)) return
        owned.add(id)
        prefs.edit().putStringSet(KEY_OWNED, owned.toSet()).apply()
    }

    fun owns(id: String): Boolean = owned.contains(id)

    fun addScore(points: Int) {
        score += points
        prefs.edit().putInt(KEY_SCORE, score).apply()
        if (score >= 1000) unlockBadge("score1000")
    }

    /** 购买装备，成功返回 true。 */
    fun purchase(id: String): Boolean {
        if (owns(id)) return false
        // 秘密神器只能靠找秘密点拿，花钱买不到
        if (ShopCatalog.charm(id)?.secret == true) {
            toast = "秘密神器要集齐 10 个秘密点才能解锁"
            return false
        }
        val price = priceOf(id) ?: return false
        if (score < price) {
            toast = "积分不够，再整几个积木去"
            return false
        }
        score -= price
        owned.add(id)
        prefs.edit()
            .putInt(KEY_SCORE, score)
            .putStringSet(KEY_OWNED, owned.toSet())
            .apply()
        toast = "已解锁，快戴上试试"
        return true
    }

    fun equip(id: String) {
        when {
            ShopCatalog.snowballs.any { it.id == id } -> {
                ownedSnowball = id
                prefs.edit().putString(KEY_SNOWBALL, id).apply()
            }
            ShopCatalog.gloves.any { it.id == id } -> {
                ownedGlove = id
                prefs.edit().putString(KEY_GLOVE, id).apply()
            }
            ShopCatalog.charms.any { it.id == id } ->
                ownedCharm = if (ownedCharm == id) "" else id
        }
        if (ShopCatalog.charms.any { it.id == id }) {
            prefs.edit().putString(KEY_CHARM, ownedCharm).apply()
        }
    }

    private fun priceOf(id: String): Int? =
        ShopCatalog.snowballs.firstOrNull { it.id == id }?.price
            ?: ShopCatalog.gloves.firstOrNull { it.id == id }?.price
            ?: ShopCatalog.charms.firstOrNull { it.id == id }?.price

    private companion object {
        const val KEY_SCORE = "score"
        const val KEY_OWNED = "owned"
        const val KEY_SNOWBALL = "snowball"
        const val KEY_GLOVE = "glove"
        const val KEY_CHARM = "charm"
        const val KEY_ROUNDS = "rounds"
        const val KEY_BADGES = "badges"
        const val KEY_TOTAL_KNOCK = "total_knock"
        const val KEY_CLEARS = "clears"
        const val KEY_BOSS = "boss_kills"
        const val KEY_DEX = "boss_dex"
        const val KEY_BEST_ROUND = "best_round"
        const val KEY_BEST_KILL = "best_kill"
        const val KEY_SECRET = "secret_count"
        const val KEY_POWERUPS = "powerup_count"
        const val KEY_MR_MODE = "mr_mode"
    }
}

