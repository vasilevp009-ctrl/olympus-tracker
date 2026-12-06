package com.olympus.tracker

import android.graphics.Rect
import java.math.BigDecimal
import java.util.Locale

class GameRecognizer {

    enum class GameMode {
        NORMAL,
        BONUS,
        SUPER_BONUS,
        UNKNOWN
    }

    data class TextBlock(
        val text: String,
        val bounds: Rect
    )

    data class GameFrame(
        val timestamp: Long,
        val mode: GameMode,
        val balance: BigDecimal?,
        val bet: BigDecimal?,
        val win: BigDecimal?,
        val currency: String?,
        val freeSpinsRemaining: Int?,
        val freeSpinsTotal: Int?,
        val extraFreeSpins: Int?,
        val multipliers: List<Int>,
        val scatterCount: Int?,
        val cascades: Int?,
        val rawText: String
    )

    private val balanceLabels = listOf(
        "БАЛАНС",
        "BALANCE",
        "КРЕДИТ",
        "CREDIT"
    )

    private val betLabels = listOf(
        "СТАВКА",
        "BET",
        "TOTAL BET"
    )

    private val winLabels = listOf(
        "ВЫИГРЫШ",
        "WIN",
        "TOTAL WIN",
        "ВЫПЛАТА"
    )

    private val freeSpinLabels = listOf(
        "FREE SPINS",
        "FREE SPIN",
        "ФРИСПИН",
        "БЕСПЛАТНЫХ ВРАЩЕНИЙ",
        "БЕСПЛАТНЫЕ ВРАЩЕНИЯ",
        "БЕСПЛАТНЫХ СПИНОВ"
    )

    private val numberPattern = Regex(
        """\d+(?:[ \u00A0]\d{3})*(?:[.,]\d+)*"""
    )

    private val multiplierPattern = Regex(
        """(?i)(?:[xх×]\s*(\d{1,5})|(\d{1,5})\s*[xх×])"""
    )

    private val fractionPattern = Regex(
        """(\d{1,3})\s*(?:/|OF|ИЗ)\s*(\d{1,3})""",
        RegexOption.IGNORE_CASE
    )

    private val extraPattern = Regex(
        """\+\s*(\d{1,3})"""
    )

    fun recognize(
        blocks: List<TextBlock>,
        timestamp: Long = System.currentTimeMillis()
    ): GameFrame {

        val ordered = blocks.sortedWith(
            compareBy<TextBlock> {
                it.bounds.top
            }.thenBy {
                it.bounds.left
            }
        )

        val rawText = ordered.joinToString("\n") {
            it.text
        }

        val text = normalize(rawText)

        val freeSpinBlocks = ordered.filter { block ->
            containsAny(
                normalize(block.text),
                freeSpinLabels
            )
        }

        val freeSpinText = freeSpinBlocks
            .joinToString("\n") { it.text }

        val fraction = fractionPattern.find(
            normalize(freeSpinText)
        )

        val remaining = fraction
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()

        val total = fraction
            ?.groupValues
            ?.getOrNull(2)
            ?.toIntOrNull()

        val validCounter =
            remaining != null &&
            total != null &&
            remaining >= 0 &&
            total > 0 &&
            remaining <= total

        val extra = extraPattern
            .find(freeSpinText)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()

        val mode = when {

            validCounter &&
                (
                    text.contains("SUPER BONUS") ||
                    text.contains("SUPER FREE SPINS") ||
                    text.contains("СУПЕР БОНУС")
                ) -> GameMode.SUPER_BONUS

            validCounter -> GameMode.BONUS

            else -> GameMode.UNKNOWN
        }

        return GameFrame(
            timestamp = timestamp,
            mode = mode,
            balance = findMoney(
                ordered,
                balanceLabels
            ),
            bet = findMoney(
                ordered,
                betLabels
            ),
            win = findMoney(
                ordered,
                winLabels
            ),
            currency = findCurrency(text),
            freeSpinsRemaining =
                if (validCounter) remaining else null,
            freeSpinsTotal =
                if (validCounter) total else null,
            extraFreeSpins = extra,
            multipliers = findMultipliers(text),
            scatterCount = null,
            cascades = null,
            rawText = rawText
        )
    }

    private fun normalize(value: String): String {

        return value
            .uppercase(Locale.ROOT)
            .replace('\u00A0', ' ')
            .replace('Ё', 'Е')
            .trim()
    }

    private fun containsAny(
        text: String,
        labels: List<String>
    ): Boolean {

        return labels.any { label ->
            text.contains(label)
        }
    }

    private fun findMoney(
        blocks: List<TextBlock>,
        labels: List<String>
    ): BigDecimal? {

        for (block in blocks) {

            val text = normalize(block.text)

            val label = labels
                .sortedByDescending { it.length }
                .firstOrNull {
                    text.contains(it)
                } ?: continue

            val afterLabel = text.substringAfter(label)

            val direct = extractMoney(afterLabel)

            if (direct != null) {
                return direct
            }

            val height = block.bounds.height()
                .coerceAtLeast(1)

            val nearby = blocks.filter { candidate ->

                if (candidate === block) {
                    false
                } else {

                    val rect = candidate.bounds

                    val sameRow =
                        kotlin.math.abs(
                            rect.centerY() -
                                block.bounds.centerY()
                        ) <= height

                    val rightSide =
                        rect.left >= block.bounds.right &&
                        rect.left - block.bounds.right <=
                            height * 8

                    val below =
                        rect.top >= block.bounds.bottom &&
                        rect.top - block.bounds.bottom <=
                            height * 3

                    val horizontalOverlap =
                        rect.left < block.bounds.right &&
                        rect.right > block.bounds.left

                    (sameRow && rightSide) ||
                        (below && horizontalOverlap)
                }
            }.sortedBy { candidate ->

                kotlin.math.abs(
                    candidate.bounds.centerX() -
                        block.bounds.centerX()
                ) +
                kotlin.math.abs(
                    candidate.bounds.centerY() -
                        block.bounds.centerY()
                )
            }

            for (candidate in nearby) {

                val candidateText =
                    normalize(candidate.text)

                if (
                    containsAny(
                        candidateText,
                        balanceLabels +
                            betLabels +
                            winLabels
                    )
                ) {
                    continue
                }

                val money = extractMoney(
                    candidateText
                )

                if (money != null) {
                    return money
                }
            }
        }

        return null
    }

    private fun extractMoney(
        value: String
    ): BigDecimal? {

        val matches = numberPattern
            .findAll(value)
            .toList()

        if (matches.size != 1) {
            return null
        }

        return parseMoney(
            matches.first().value
        )
    }

    private fun parseMoney(
        value: String
    ): BigDecimal? {

        var clean = value
            .replace(" ", "")
            .replace("\u00A0", "")

        val lastComma = clean.lastIndexOf(',')
        val lastDot = clean.lastIndexOf('.')

        val lastSeparator = maxOf(
            lastComma,
            lastDot
        )

        if (lastSeparator >= 0) {

            val decimals =
                clean.length - lastSeparator - 1

            clean = when {

                decimals in 1..2 -> {

                    val integerPart = clean
                        .substring(0, lastSeparator)
                        .replace(",", "")
                        .replace(".", "")

                    val decimalPart = clean
                        .substring(lastSeparator + 1)

                    "$integerPart.$decimalPart"
                }

                decimals == 3 -> {

                    clean
                        .replace(",", "")
                        .replace(".", "")
                }

                else -> return null
            }
        }

        return clean
            .toBigDecimalOrNull()
            ?.takeIf {
                it >= BigDecimal.ZERO
            }
    }

    private fun findCurrency(
        text: String
    ): String? {

        return when {

            text.contains("BYN") ||
                text.contains("БЕЛ. РУБ") -> "BYN"

            text.contains("USD") ||
                text.contains("$") -> "USD"

            text.contains("EUR") ||
                text.contains("€") -> "EUR"

            text.contains("RUB") ||
                text.contains("₽") -> "RUB"

            text.contains("KZT") ||
                text.contains("₸") -> "KZT"

            else -> null
        }
    }

    private fun findMultipliers(
        text: String
    ): List<Int> {

        return multiplierPattern
            .findAll(text)
            .mapNotNull { match ->

                val first = match
                    .groupValues
                    .getOrNull(1)
                    ?.toIntOrNull()

                val second = match
                    .groupValues
                    .getOrNull(2)
                    ?.toIntOrNull()

                first ?: second
            }
            .filter { it >= 2 }
            .toList()
    }
}
