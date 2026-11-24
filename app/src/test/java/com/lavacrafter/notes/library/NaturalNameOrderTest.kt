package com.lavacrafter.notes.library

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import kotlin.math.sign
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalNameOrderTest {
    @Test
    fun leadingNumbersSortByValue() {
        assertEquals(
            listOf("1", "2", "3", "10", "11", "12"),
            listOf("1", "10", "11", "12", "2", "3").sortedWith(NaturalNameOrder),
        )
        assertEquals(
            listOf("1 intro", "2 setup", "10 appendix"),
            listOf("10 appendix", "2 setup", "1 intro").sortedWith(NaturalNameOrder),
        )
    }

    @Test
    fun embeddedNumbersSortByValue() {
        assertEquals(
            listOf("第2章", "第10章", "第100章"),
            listOf("第100章", "第10章", "第2章").sortedWith(NaturalNameOrder),
        )
        assertEquals(listOf("v1.2", "v1.10", "v2.0"), listOf("v1.10", "v2.0", "v1.2").sortedWith(NaturalNameOrder))
    }

    @Test
    fun fullWidthDigitsCompareByValueAndMixWithAscii() {
        assertEquals(
            listOf("第２章", "第3章", "第１０章", "第1１章"),
            listOf("第１０章", "第1１章", "第3章", "第２章").sortedWith(NaturalNameOrder),
        )
        assertTrue(NaturalNameOrder.compare("2", "２") < 0)
        assertTrue(NaturalNameOrder.compare("２", "02") < 0)
    }

    @Test
    fun lettersIgnoreCaseAndNumbersStillCompareByValue() {
        assertEquals(listOf("a2", "A10", "b1"), listOf("b1", "A10", "a2").sortedWith(NaturalNameOrder))
        assertEquals(
            listOf("ALPHA 2", "alpha 2", "Alpha 10", "Beta"),
            listOf("Alpha 10", "Beta", "alpha 2", "ALPHA 2").sortedWith(NaturalNameOrder),
        )
    }

    @Test
    fun textOnlyNamesKeepTheCaseInsensitiveOrder() {
        val names = listOf("Zulu", "apple", "Alpha", "beta", "Nested", "第一章", "_draft", "Draft-b")
        val expected = names.sortedWith(String.CASE_INSENSITIVE_ORDER.thenComparing(naturalOrder()))
        assertEquals(expected, names.sortedWith(NaturalNameOrder))
    }

    @Test
    fun equalValuesHaveAFixedOrder() {
        assertTrue(NaturalNameOrder.compare("1", "01") < 0)
        assertTrue(NaturalNameOrder.compare("01", "001") < 0)
        assertTrue(NaturalNameOrder.compare("0", "00") < 0)
        assertTrue(NaturalNameOrder.compare("Note", "note") != 0)
        assertEquals(0, NaturalNameOrder.compare("note 7", "note 7"))
        assertEquals(listOf("1", "01", "2"), listOf("2", "01", "1").sortedWith(NaturalNameOrder))
    }

    @Test
    fun numbersLongerThanLongDoNotOverflow() {
        val huge = "9".repeat(40)
        val larger = "1" + "0".repeat(40)
        assertEquals(listOf("2", huge, larger), listOf(larger, huge, "2").sortedWith(NaturalNameOrder))
    }

    @Test
    fun orderIsTotalAndSortingIsDeterministic() {
        val random = Random(163)
        val alphabet = listOf("0", "1", "2", "9", "10", "00", "０", "２", "１０", "a", "A", "b", "-", " ", ".", "第", "章", "_", "～")
        val names = List(120) { List(random.nextInt(0, 5)) { alphabet.random(random) }.joinToString("") }

        for (a in names) {
            assertEquals(0, NaturalNameOrder.compare(a, a))
            for (b in names) {
                val ab = NaturalNameOrder.compare(a, b)
                assertEquals("antisymmetry for '$a' / '$b'", ab.sign, -NaturalNameOrder.compare(b, a).sign)
                if (ab == 0) assertEquals("only identical names are equal", a, b)
            }
        }
        val sorted = names.sortedWith(NaturalNameOrder)
        for (index in 1 until sorted.size) {
            assertTrue(NaturalNameOrder.compare(sorted[index - 1], sorted[index]) <= 0)
        }
        for (a in sorted.indices step 7) for (b in a until sorted.size step 5) for (c in b until sorted.size step 3) {
            assertTrue("transitivity", NaturalNameOrder.compare(sorted[a], sorted[c]) <= 0)
        }
        repeat(5) { assertEquals(sorted, names.shuffled(random).sortedWith(NaturalNameOrder)) }
    }
}
