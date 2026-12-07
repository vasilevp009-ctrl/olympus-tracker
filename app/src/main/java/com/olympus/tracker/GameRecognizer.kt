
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

    private data class MoneyValue(
        val amount: BigDecimal,
        val currency: String
    )

    private val balanceLabels = listOf(
        "БАЛАНС",
        "BALANCE",
        "КРЕДИТ",
        "CREDIT"
    )

    private val betLabels = listOf(
        "СТАВКА",
        "TOTAL BET",
        "BET"
    )

    private val winLabels = listOf(
        "ВЫИГРЫШ",
        "TOTAL WIN",
        "WIN",
        "ВЫПЛАТА"
    )

    private val currencyPattern =
        """(?:BYN|BR|ВR|BР|ВР|USD|EUR|RUB|KZT|[$€₽₸])"""

    private val amountPattern =
        """(?:\d{1,3}(?: \d{3})+|\d+)[.,]\d{2}"""

    private val prefixMoneyPattern = Regex(
        """^\s*($currencyPattern)\s*($amountPattern)\s*$"""
    )

    private val suffixMoneyPattern = Regex(
        """^\s*($amountPattern)\s*($currencyPattern)\s*$"""
    )

    private val freeSpinLabels = listOf(
        "FREE SPINS",
        "FREE SPIN",
        "ФРИСПИН",
        "БЕСПЛАТНЫХ ВРАЩЕНИЙ",
        "БЕСПЛАТНЫЕ ВРАЩЕНИЯ",
        "БЕСПЛАТНЫХ СПИНОВ",
        "БЕСПЛАТНЫЕ СПИНЫ"
    )

    private val fractionPattern = Regex(
        """(\d{1,3})\s*(?:/|OF|ИЗ)\s*(\d{1,3})"""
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

        val balance = findMoney(
            ordered,
            balanceLabels
        )

        val bet = findMoney(
            ordered,
            betLabels
        )

        val win = findMoney(
            ordered,
            winLabels
        )

        val currencies = listOfNotNull(
            balance?.currency,
            bet?.currency,
            win?.currency
        ).distinct()

        val currency = currencies.singleOrNull()

        val currencyConflict =
            currencies.size > 1

        val freeSpinText = ordered
            .map { normalize(it.text) }
            .filter { line ->
                freeSpinLabels.any {
                    line.contains(it)
                } &&
                !line.contains("КУПИТЬ") &&
                !line.contains("BUY")
            }
            .joinToString("\n")

        val fraction =
            fractionPattern.find(freeSpinText)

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

        val extra = if (validCounter) {

            extraPattern
                .find(freeSpinText)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()

        } else {

            null
        }

        val normalStatus =
            text.contains("ДЕЛАЙТЕ ВАШИ СТАВКИ") ||
            text.contains("PLACE YOUR BETS")

        val mode = when {

            validCounter &&
                (
                    freeSpinText.contains("SUPER") ||
                    freeSpinText.contains("СУПЕР")
                ) -> GameMode.SUPER_BONUS

            validCounter -> GameMode.BONUS

            normalStatus &&
                balance != null &&
                bet != null &&
                !currencyConflict -> GameMode.NORMAL

            else -> GameMode.UNKNOWN
        }

        return GameFrame(
            timestamp = timestamp,
            mode = mode,

            balance = if (currencyConflict) {
                null
            } else {
                balance?.amount
            },

            bet = if (currencyConflict) {
                null
            } else {
                bet?.amount?.takeIf {
                    it > BigDecimal.ZERO
                }
            },

            win = if (currencyConflict) {
                null
            } else {
                win?.amount
            },

            currency = currency,

            freeSpinsRemaining =
                if (validCounter) remaining else null,

            freeSpinsTotal =
                if (validCounter) total else null,

            extraFreeSpins = extra,

            multipliers = emptyList(),

            scatterCount = null,

            cascades = null,

            rawText = rawText
        )
    }

    private fun normalize(
        value: String
    ): String {

        return value
            .uppercase(Locale.ROOT)
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace('Ё', 'Е')
            .replace(
                Regex("""[ \t]+"""),
                " "
            )
            .trim()
    }

    private fun findMoney(
        blocks: List<TextBlock>,
        labels: List<String>
    ): MoneyValue? {

        val results =
            mutableListOf<MoneyValue>()

        for (block in blocks) {

            val text = normalize(block.text)

            val label = labels
                .sortedByDescending {
                    it.length
                }
                .firstOrNull {
                    text.startsWith(it)
                } ?: continue

            val value = text
                .substring(label.length)
                .trim()
                .trimStart(':', '=')
                .trim()

            val money = parseMoney(value)

            if (money != null) {
                results.add(money)
            }
        }

        return results
            .distinct()
            .singleOrNull()
    }

    private fun parseMoney(
        value: String
    ): MoneyValue? {

        val text = normalize(value)

        val prefix =
            prefixMoneyPattern.matchEntire(text)

        val suffix =
            suffixMoneyPattern.matchEntire(text)

        val currencyText: String
        val amountText: String

        when {

            prefix != null -> {

                currencyText =
                    prefix.groupValues[1]

                amountText =
                    prefix.groupValues[2]
            }

            suffix != null -> {

                amountText =
                    suffix.groupValues[1]

                currencyText =
                    suffix.groupValues[2]
            }

            else -> return null
        }

        val currency =
            normalizeCurrency(currencyText)
                ?: return null

        val amount = amountText
            .replace(" ", "")
            .replace(',', '.')
            .toBigDecimalOrNull()
            ?: return null

        if (amount < BigDecimal.ZERO) {
            return null
        }

        return MoneyValue(
            amount = amount,
            currency = currency
        )
    }

    private fun normalizeCurrency(
        value: String
    ): String? {

        return when (value) {

            "BYN",
            "BR",
            "ВR",
            "BР",
            "ВР" -> "BYN"

            "USD",
            "$" -> "USD"

            "EUR",
            "€" -> "EUR"

            "RUB",
            "₽" -> "RUB"

            "KZT",
            "₸" -> "KZT"

            else -> null
        }
    }
}
