package com.landosol.toolbox.labyrinth

import kotlin.math.abs

// At the top of a 2-row shop the lower row's buttons are clipped. Its titles,
// role badges and SOLD seals are still visible. These are evidence, never targets.
internal class LabyrinthShelfRead private constructor(val cards: List<Card>) {
    class Card(val sold: Boolean, private val title: IntArray, private val badge: IntArray) {
        fun agrees(other: Card): Boolean = sold == other.sold && (sold ||
            (similar(title, other.title, 372, 50) && similar(badge, other.badge, 60, 52)))
    }

    fun agrees(other: LabyrinthShelfRead) = cards.indices.all { cards[it].agrees(other.cards[it]) }
    companion object {
        private val recent = linkedMapOf<Long, LabyrinthShelfRead>()
        @JvmStatic @Synchronized fun read(stamp: Long) = recent[stamp]
        private fun similar(a: IntArray, b: IntArray, width: Int, height: Int): Boolean {
            // Adjacent columns are separated by a fractional number of scaled pixels.
            for (dx in -3..3) {
                var ink = 0
                var errors = 0
                for (y in 1 until height step 2) for (x in 4 until width - 4 step 2) {
                    val j = y * width + x
                    if (a[j] >= 195 && b[j+dx] >= 195) continue
                    ink++
                    if (abs(a[j]-b[j+dx]) > 64) errors++
                }
                if (ink >= 65 && errors * 6 <= ink) return true
            }
            return false
        }

        @JvmStatic @Synchronized fun capture(stamp: Long, pixels: IntArray) {
            recent.remove(stamp)
            if (pixels.size != 1920*1080) return
            fun crop(x: Int, y: Int, w: Int, h: Int) = IntArray(w*h) { i ->
                val c = pixels[(y+i/w)*1920+x+i%w]
                ((c shr 16 and 255) + 2*(c shr 8 and 255) + (c and 255))/4
            }
            val cards = (0..2).map { col ->
                val x = 128 + col * 576
                var red = 0
                var shade = 0
                for (y in 704..855 step 4) for (i in x+120..x+348 step 4) {
                    val c = pixels[y*1920+i]
                    if ((c shr 16 and 255)>200 && (c shr 8 and 255)<128 && (c and 255)<158) red++
                }
                for (y in 765..838 step 4) for (i in x+366..x+412 step 4) {
                    val c = pixels[y*1920+i]
                    if ((c shr 16 and 255) in 140..211 && (c and 255) > (c shr 16 and 255)+12) shade++
                }
                val sold = red in 500..1000 && shade>170
                if (!sold && (red > 10 || shade > 20)) return
                Card(sold, crop(x,625,372,50), crop(x+66,785,60,52))
            }
            if (recent.size >= 8) recent.remove(recent.keys.first())
            recent[stamp] = LabyrinthShelfRead(cards)
        }
    }
}
