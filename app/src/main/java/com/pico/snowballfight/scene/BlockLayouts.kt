package com.pico.snowballfight.scene

import com.pico.spatial.core.math.Color4
import kotlin.random.Random

/** 积木单元的几何形状。 */
enum class BlockShape { Box, Sphere, Cylinder }

/**
 * 一种积木造型。
 *
 * rows 是从最上面一行开始的字符画：'#' 实心块、'.' 空位。
 * forcedShape 不为空时整幅图案统一换成同一种几何体（积木版 / 圆球版 / 圆筒版）。
 */
data class BlockLayout(
    val name: String,
    val rows: List<String>,
    val colors: List<Color4>,
    val forcedShape: BlockShape? = null,
)

/**
 * 100 种积木造型：50 幅字符画 × 2 种几何变体。
 * 每幅画最多 5 列 × 4 行、15 块积木，都是兔子、小狗、星星、城堡这类一眼能认出来的小造型。
 */
object BlockLayouts {

    /** 单局积木数量上限。 */
    const val MAX_BLOCKS = 15

    private val PALETTES: List<List<Color4>> = listOf(
        // 糖果
        listOf(
            Color4(0.88f, 0.30f, 0.32f, 1f),
            Color4(0.97f, 0.62f, 0.30f, 1f),
            Color4(0.98f, 0.85f, 0.40f, 1f),
            Color4(0.96f, 0.96f, 0.96f, 1f),
        ),
        // 冰雪
        listOf(
            Color4(0.30f, 0.55f, 0.86f, 1f),
            Color4(0.46f, 0.76f, 0.95f, 1f),
            Color4(0.72f, 0.90f, 0.98f, 1f),
            Color4(0.98f, 0.98f, 1f, 1f),
        ),
        // 森林
        listOf(
            Color4(0.20f, 0.55f, 0.36f, 1f),
            Color4(0.45f, 0.72f, 0.42f, 1f),
            Color4(0.86f, 0.72f, 0.42f, 1f),
            Color4(0.94f, 0.92f, 0.82f, 1f),
        ),
        // 木屋
        listOf(
            Color4(0.72f, 0.42f, 0.24f, 1f),
            Color4(0.90f, 0.66f, 0.40f, 1f),
            Color4(0.62f, 0.46f, 0.34f, 1f),
            Color4(0.95f, 0.85f, 0.70f, 1f),
        ),
        // 梦幻
        listOf(
            Color4(0.62f, 0.34f, 0.78f, 1f),
            Color4(0.86f, 0.46f, 0.72f, 1f),
            Color4(0.98f, 0.74f, 0.86f, 1f),
            Color4(0.98f, 0.94f, 0.72f, 1f),
        ),
        // 节庆
        listOf(
            Color4(0.86f, 0.24f, 0.24f, 1f),
            Color4(0.28f, 0.40f, 0.60f, 1f),
            Color4(0.96f, 0.82f, 0.34f, 1f),
            Color4(0.90f, 0.94f, 0.98f, 1f),
        ),
    )

    private val PATTERNS: List<Pair<String, List<String>>> = listOf(
        "兔子" to listOf(
            "#...#",
            "#...#",
            "#####",
            ".#.#.",
        ),
        "小狗" to listOf(
            "#...#",
            "#####",
            "#####",
            "#...#",
        ),
        "小猫" to listOf(
            "#...#",
            "##.##",
            ".###.",
            "#.#.#",
        ),
        "小熊" to listOf(
            "#...#",
            "#####",
            ".###.",
            ".###.",
        ),
        "熊猫" to listOf(
            ".###.",
            "#.#.#",
            "#####",
            ".###.",
        ),
        "狐狸" to listOf(
            "#...#",
            "#####",
            ".###.",
            "..#..",
        ),
        "小猪" to listOf(
            ".###.",
            "#####",
            "#####",
            ".#.#.",
        ),
        "小鹿" to listOf(
            "#.#.#",
            "#.#.#",
            ".###.",
            ".#.#.",
        ),
        "企鹅" to listOf(
            ".###.",
            "#.#.#",
            "#####",
            ".###.",
        ),
        "小鸟" to listOf(
            "..#..",
            ".###.",
            "#####",
            ".###.",
        ),
        "小鱼" to listOf(
            "..#..",
            ".####",
            "#####",
            ".#.#.",
        ),
        "螃蟹" to listOf(
            "#.#.#",
            "#####",
            ".###.",
            "#.#.#",
        ),
        "章鱼" to listOf(
            ".###.",
            "#####",
            "#####",
            "#.#.#",
        ),
        "乌龟" to listOf(
            ".###.",
            "##.##",
            "#####",
            "#.#.#",
        ),
        "蜗牛" to listOf(
            "..##.",
            ".####",
            "#####",
            "#...#",
        ),
        "蝴蝶" to listOf(
            "#.#.#",
            ".###.",
            "#####",
            "..#..",
        ),
        "雪人" to listOf(
            ".###.",
            ".###.",
            "#####",
            "#####",
        ),
        "雪花" to listOf(
            "#.#.#",
            ".###.",
            "#####",
            ".###.",
        ),
        "星星" to listOf(
            "..#..",
            ".###.",
            "#####",
            ".#.#.",
        ),
        "房子" to listOf(
            "..#..",
            ".###.",
            "#####",
            "#.#.#",
        ),
        "圣诞树" to listOf(
            "..#..",
            ".###.",
            ".###.",
            "#####",
        ),
        "礼物盒" to listOf(
            "#.#.#",
            "#####",
            "#.#.#",
            "#####",
        ),
        "拱门" to listOf(
            ".###.",
            "#...#",
            "#...#",
            "#...#",
        ),
        "小桥" to listOf(
            "#####",
            "#...#",
            "#...#",
            "#...#",
        ),
        "十字" to listOf(
            "..#..",
            "..#..",
            "#####",
            "..#..",
        ),
        "塔楼" to listOf(
            ".###.",
            ".###.",
            "#####",
            "#####",
        ),
        "城墙" to listOf(
            "#.#.#",
            "#####",
            "#.#.#",
            "#.#.#",
        ),
        "城堡" to listOf(
            "#.#.#",
            "#####",
            ".###.",
            "#.#.#",
        ),
        "城门" to listOf(
            ".###.",
            "#...#",
            "#.#.#",
            "#####",
        ),
        "帆船" to listOf(
            "..#..",
            ".##..",
            "#####",
            ".###.",
        ),
        "小汽车" to listOf(
            ".###.",
            "#####",
            "#...#",
            "#.#.#",
        ),
        "火车" to listOf(
            ".###.",
            "#####",
            "#.#.#",
            "#.#.#",
        ),
        "机器人" to listOf(
            "#.#.#",
            ".###.",
            "#####",
            "#.#.#",
        ),
        "爱心" to listOf(
            "#.#.#",
            "#####",
            ".###.",
            "..#..",
        ),
        "皇冠" to listOf(
            "#.#.#",
            "#.#.#",
            "#####",
            ".###.",
        ),
        "蘑菇" to listOf(
            ".###.",
            "#####",
            "..#..",
            ".###.",
        ),
        "仙人掌" to listOf(
            "..#..",
            "#.#.#",
            "#####",
            "..#..",
        ),
        "冰淇淋" to listOf(
            ".###.",
            "#####",
            ".###.",
            "..#..",
        ),
        "铅笔" to listOf(
            "...##",
            "..###",
            ".###.",
            "###..",
        ),
        "沙漏" to listOf(
            "#####",
            ".###.",
            "..#..",
            "#####",
        ),
        "风车" to listOf(
            "#.#.#",
            ".#.#.",
            "#####",
            "..#..",
        ),
        "秋千" to listOf(
            "#####",
            "#...#",
            "#.#.#",
            "#...#",
        ),
        "雪橇" to listOf(
            "...##",
            "#####",
            "#...#",
            "#.#.#",
        ),
        "圣诞老人" to listOf(
            ".###.",
            "#.#.#",
            "#####",
            ".#.#.",
        ),
        "铃铛" to listOf(
            "..#..",
            ".###.",
            "#####",
            "#####",
        ),
        "蜡烛" to listOf(
            "..#..",
            ".###.",
            "..#..",
            ".###.",
        ),
        "灯笼" to listOf(
            ".###.",
            "#####",
            "#####",
            ".###.",
        ),
        "梯子" to listOf(
            "#...#",
            "#####",
            "#...#",
            "#####",
        ),
        "星星塔" to listOf(
            "..#..",
            ".#.#.",
            "#####",
            "#####",
        ),
        "雪屋" to listOf(
            ".###.",
            "#####",
            "##.##",
            "#####",
        ),
    )

    /** 50 幅图案 × 2 种变体 + 40 种随机不规则堆 = 140 种造型，前 140 局不重样。 */
    val all: List<BlockLayout> = buildList {
        PATTERNS.forEachIndexed { index, (name, rows) ->
            val palette = PALETTES[index % PALETTES.size]
            add(BlockLayout("$name·积木版", rows, palette, null))
            val variantName: String
            val variantShape: BlockShape
            if (index % 2 == 0) {
                variantName = "圆球版"
                variantShape = BlockShape.Sphere
            } else {
                variantName = "雪块版"
                variantShape = BlockShape.Cylinder
            }
            add(BlockLayout("$name·$variantName", rows, palette, variantShape))
        }
        addAll(proceduralLayouts())
    }

    /**
     * 40 种随机生成的不规则堆：宽高、疏密、缺口都随机，
     * 保证互不重复，积木数量在 4~15 之间浮动，摆出来不会规整成一块砖。
     */
    private fun proceduralLayouts(): List<BlockLayout> {
        val result = mutableListOf<BlockLayout>()
        val seen = mutableSetOf<String>()
        var guard = 0
        while (result.size < 40 && guard < 3000) {
            guard++
            val width = 3 + Random.nextInt(3)
            val height = 2 + Random.nextInt(3)
            val rows = mutableListOf<String>()
            for (row in 0 until height) {
                val builder = StringBuilder()
                for (col in 0 until width) {
                    val edge = row == 0 || col == 0 || col == width - 1
                    val density = if (edge) 0.5f else 0.82f
                    builder.append(if (Random.nextFloat() < density) '#' else '.')
                }
                rows.add(builder.toString())
            }
            val count = rows.sumOf { line -> line.count { it == '#' } }
            if (count < 4 || count > MAX_BLOCKS) continue
            if (!isConnected(rows)) continue
            val signature = rows.joinToString("/")
            if (!seen.add(signature)) continue
            result.add(
                BlockLayout(
                    name = "随机堆 ${result.size + 1}",
                    rows = rows,
                    colors = PALETTES.random(),
                ),
            )
        }
        return result
    }

    /** 四连通检查，避免刷出悬空的孤块。 */
    private fun isConnected(rows: List<String>): Boolean {
        val height = rows.size
        val width = rows[0].length
        val start = rows.indices.firstNotNullOfOrNull { r ->
            rows[r].indices.firstOrNull { c -> rows[r][c] == '#' }?.let { c -> r to c }
        } ?: return false
        val visited = mutableSetOf<Pair<Int, Int>>()
        val queue = ArrayDeque<Pair<Int, Int>>()
        queue.addLast(start)
        visited.add(start)
        while (queue.isNotEmpty()) {
            val (r, c) = queue.removeFirst()
            listOf(r - 1 to c, r + 1 to c, r to c - 1, r to c + 1).forEach { (nr, nc) ->
                if (nr in 0 until height && nc in 0 until width &&
                    rows[nr][nc] == '#' && visited.add(nr to nc)
                ) {
                    queue.addLast(nr to nc)
                }
            }
        }
        val total = rows.sumOf { line -> line.count { it == '#' } }
        return visited.size == total
    }
}

/**
 * 洗牌式取牌：一轮内不重复，牌堆见底后重新洗，且不会跟上一局撞。
 */
class LayoutDeck(private val total: Int) {
    private val queue = ArrayDeque<Int>()
    private var last = -1

    fun next(): Int {
        if (queue.isEmpty()) {
            val pool = (0 until total).filter { it != last }.toMutableList()
            pool.shuffle(Random)
            queue.addAll(pool)
        }
        val index = queue.removeFirst()
        last = index
        return index
    }
}
