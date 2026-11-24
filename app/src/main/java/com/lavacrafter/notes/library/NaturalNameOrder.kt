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

/**
 * Case-insensitive "natural" name order: runs of ASCII digits compare by numeric value, so
 * `2` sorts before `10` and `第2章` before `第10章` (#163).
 *
 * Digit runs are compared by length after stripping leading zeros, then digit by digit, so
 * arbitrarily long numbers never overflow. Everything else compares like
 * [String.CASE_INSENSITIVE_ORDER]. Names that are still equal are ordered by fewer leading
 * zeros first, then [String.CASE_INSENSITIVE_ORDER], then [String.compareTo], so this is a
 * total order and sorting is deterministic.
 */
internal object NaturalNameOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        var leadingZeroTieBreak = 0
        while (i < a.length && j < b.length) {
            if (a[i].isAsciiDigit() && b[j].isAsciiDigit()) {
                val aStart = i
                val bStart = j
                while (i < a.length && a[i].isAsciiDigit()) i++
                while (j < b.length && b[j].isAsciiDigit()) j++
                // Keep at least one digit so "0" and "000" both compare as the value 0.
                var aSignificant = aStart
                while (aSignificant < i - 1 && a[aSignificant] == '0') aSignificant++
                var bSignificant = bStart
                while (bSignificant < j - 1 && b[bSignificant] == '0') bSignificant++
                val aLength = i - aSignificant
                val bLength = j - bSignificant
                if (aLength != bLength) return aLength.compareTo(bLength)
                for (k in 0 until aLength) {
                    val digit = a[aSignificant + k].compareTo(b[bSignificant + k])
                    if (digit != 0) return digit
                }
                if (leadingZeroTieBreak == 0) {
                    leadingZeroTieBreak = (aSignificant - aStart).compareTo(bSignificant - bStart)
                }
            } else {
                val char = compareIgnoreCase(a[i], b[j])
                if (char != 0) return char
                i++
                j++
            }
        }
        val remaining = (a.length - i).compareTo(b.length - j)
        if (remaining != 0) return remaining
        if (leadingZeroTieBreak != 0) return leadingZeroTieBreak
        val ignoringCase = String.CASE_INSENSITIVE_ORDER.compare(a, b)
        if (ignoringCase != 0) return ignoringCase
        return a.compareTo(b)
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    /** Same per-character rule as [String.CASE_INSENSITIVE_ORDER]. */
    private fun compareIgnoreCase(a: Char, b: Char): Int {
        if (a == b) return 0
        val upperA = a.uppercaseChar()
        val upperB = b.uppercaseChar()
        if (upperA == upperB) return 0
        return upperA.lowercaseChar().compareTo(upperB.lowercaseChar())
    }
}
