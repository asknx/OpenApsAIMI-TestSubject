package app.aaps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

internal data class Prize(val name: String, val stars: Int = 0, val tirDays: Int = 0) {
    fun available(book: RewardBook) = book.stars >= stars && book.unlockedTir(tirDays)
}

internal val skies = listOf(
    Prize("Сумерки"), Prize("Персиковый закат", 12), Prize("Лагуна", 45), Prize("Звёздная пыль"),
    Prize("Северное сияние", tirDays = 7), Prize("Солнечное затмение", tirDays = 100)
)
internal val pets = listOf(
    Prize("Без спутника"), Prize("Призрак Зефир", 5), Prize("Кот Уголёк", 25), Prize("Летучая мышь Финик", 65),
    Prize("Лунный лис", tirDays = 14), Prize("Дракон Аметист", tirDays = 28),
    Prize("Золотой дракон", tirDays = 365), Prize("Мини-Ктулху")
)
internal val auras = listOf(
    Prize("Без эффекта"), Prize("Светлячки", 18), Prize("Метеоры", 80),
    Prize("Кольцо комет", tirDays = 50), Prize("Корона созвездий", tirDays = 180)
)

internal val palettes = listOf(
    listOf(0xFF151126, 0xFF512E67, 0xFF22192F),
    listOf(0xFF421D4A, 0xFFDB705D, 0xFF542540),
    listOf(0xFF092340, 0xFF108780, 0xFF132D49),
    listOf(0xFF161242, 0xFF663284, 0xFF270F52),
    listOf(0xFF07152F, 0xFF156859, 0xFF131834),
    listOf(0xFF170C24, 0xFF9D313B, 0xFF34142D)
)

@Composable
internal fun DressingRoom(book: RewardBook) {
    val days = book.run.current
    Text("Сокровища", style = MaterialTheme.typography.titleLarge)
    Text("★ ${book.stars}  ·  Серия TIR · $days  /  Рекорд · ${book.run.best}")
    Text("Звёзды не расходуются. Редкости за TIR остаются у тебя навсегда.", style = MaterialTheme.typography.bodySmall)
    fun equip(section: Int, index: Int) = Rewards.change {
        when (section) {
            0 -> it.copy(sky = index)
            1 -> it.copy(pet = index)
            else -> it.copy(aura = index)
        }
    }
    listOf(skies, pets, auras).forEachIndexed { section, prizes ->
        Text(listOf("Небо", "Спутники", "Магия")[section], style = MaterialTheme.typography.titleMedium)
        prizes.forEachIndexed { index, prize ->
            val selected = listOf(book.sky, book.pet, book.aura)[section] == index
            val unlocked = prize.available(book)
            OutlinedCard(onClick = { equip(section, index) }, enabled = unlocked, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(prize.name, Modifier.weight(1f))
                    Text(when {
                        selected -> "✓ Выбрано"
                        unlocked -> "Выбрать"
                        prize.tirDays > 0 -> "Серия  $days / ${prize.tirDays}"
                        else -> "★ ${prize.stars}"
                    })
                }
            }
        }
    }
}

private val spirits = listOf(
    "",
    "...wwwww.../..wwwwwww../.wwwwwwwww./.wwkwwwkww./.wwkwwwkww./.wpwwwwwpw./.wwwwwwwww./.www.w.www./.ww.....ww.",
    ".k.......k./.kk.....kk./.kppkkkppk./.kkkkkkkkk./.kyykkkyyk./.kkkkpkkkk./..kkkkkkk../...gpppg.../..kkkkkkk../..kkk.kkk..",
    ".....k...k...../k...kk...kk...k/kk..kkkkkkk..kk/kppkkwkkkwkkppk/.kpkkwkkkwkkpk./..kkkkkkkkkkk../..k..kpppk..k../......kkk......",
    "p.........p/pp.......pp/pgp.....pgp/pgpppppppgp/.ppppppppp./.pwkpppkwp./.wwwpppwww./..wwwkwww../...wwwww.../..pppgppp..",
    ".....y...y...../y...yp...py...y/py..ppppppp..yp/pypgpppppppgpyp/pgpppkwppwkppgp/.pgpppppppppgp./.p..ppwwwpp..p./...pppwywppp.../..ppppywypppp../.pp..pwwwp..pp./p...ppp.ppp...p"
)

@Composable
internal fun Enchantment(book: RewardBook?, chest: Boolean = false, frame: () -> Int) {
    if (book == null || book.sky == 0 && book.pet == 0 && book.aura == 0) return
    val sprite = remember(book.pet) { spirits[book.pet.coerceIn(0, spirits.lastIndex)].split('/') }
    Canvas(Modifier.fillMaxSize()) {
        val t = frame() * Math.PI / 12
        val p = minOf(size.width / 180, size.height / 96)
        fun pixel(x: Double, y: Double, color: Long, w: Int = 1, h: Int = 1) {
            drawRect(Color(color), Offset((x*p).toInt().toFloat(), (y*p).toInt().toFloat()), Size(p*w+0.4f, p*h+0.4f))
        }
        val cx = size.width / p / 2.0
        val cy = size.height / p / 2.0
        val gold = 0xFFFFDA73
        val mint = 0xFF82FFDB
        when (book.sky) {
            3 -> for (i in 0..65) pixel((i*37%181)/90.0*cx, 14+sin(i*1.6+t)*6+i%15, 0xFFDBB0FF)
            4 -> for (i in 0 until (2*cx).toInt() step 2) {
                val y = cy*.46 + 6*sin(i*.065+t*.2) + 3*cos(i*.13)
                pixel(i.toDouble(), y-10, 0x445CFADE, 2, 14)
                pixel(i.toDouble(), y, 0xAA80FFAB, 2, 4)
            }
            5 -> {
                val center = Offset(size.width*.16f, size.height*.48f)
                drawCircle(Color(0x88FF872D), 15*p, center)
                drawCircle(Color(gold), 12*p, center)
                drawCircle(Color(0xFF211127), 10*p, center)
            }
        }
        if (book.aura > 0) for (i in 0..11) {
            val angle = t + i * Math.PI / 6
            val x = cx + (38 + i%3*3) * cos(angle)
            val y = cy + 30 * sin(angle)
            when (book.aura) {
                1 -> pixel(x, y, gold, 2, 2)
                2 -> repeat(6) { k -> pixel(x+k, y-k, if (k == 0) gold else 0x888BF4FF) }
                3 -> repeat(8) { k -> pixel(cx+44*cos(angle-k*.042), cy+32*sin(angle-k*.042), if (k < 2) mint else 0x888479FF, 2, 2) }
                4 -> {
                    pixel(x-1, y, gold, 3)
                    pixel(x, y-1, 0xFFFFFFFF, 1, 3)
                    pixel(cx-11+i*2, 6.0, gold, 2, 2)
                    pixel(cx-11+i*2, 6.0-i%3, gold, 2, 2)
                }
            }
        }
        if (book.pet in 1..6) sprite.forEachIndexed { row, line ->
            line.forEachIndexed cell@{ col, c ->
                val color = when (c) {
                    'k' -> 0xFF100B24
                    'p' -> if (book.pet == 6) gold else 0xFFE78CFC
                    'g' -> if (book.pet == 6) 0xFFE47B21 else 0xFF8452C4
                    'y' -> gold
                    'w' -> 0xFFFFF3FE
                    else -> return@cell
                }
                pixel((if (chest) cx*.28 else cx*1.60)+col*1.5, cy*1.15+row*1.5+3*sin(t), color, 2, 2)
            }
        }
    }
}
