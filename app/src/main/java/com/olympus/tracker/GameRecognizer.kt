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

    private enum class MoneyType {
        BALANCE,
        BET,
        WIN
    }

    private val balanceLabels = listOf(
        "БАЛАНС",
        "BALANCE",
        "КРЕДИТ",
        "КРЕДИ",
        "РЕДИТ",
        "CREDIT"
    )

    private val betLabels = listOf(
        "СТАВКА",
        "СТАВКA",
        "CTABKA",
        "ТАВКА",
        "ABKA",
        "АВКА",
        "TOTAL BET",
        "BET"
    )

    private val winLabels = listOf(
        "ВЫИГРЫШ",
        "ВЫИГРЫШЬ",
        "ВЫПЛАТА",
        "TOTAL WIN",
        "WIN"
    )

    private val allLabels =
        (
            balanceLabels +
                betLabels +
                winLabels
        ).distinct()
            .sortedByDescending {
                it.length
            }

    private val labelPattern = Regex(
        "(?<![\\p{L}\\p{N}])(?:" +
            allLabels.joinToString("|") {
                Regex.escape(it)
            } +
            ")(?!\\p{L})"
    )

    private val currencyPattern =
        """(?:BYN|BR|ВR|BР|ВР|USD|EUR|RUB|KZT|[$€₽₸])"""

    private val amountPattern =
        """(?:\d{1,3}(?: \d{3})+|\d+)[.,] *\d{2}"""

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

        val moneyValues = extractMoneyValues(
            ordered
        )

        val balance = moneyValues[
            MoneyType.BALANCE
        ]

        val bet = moneyValues[
            MoneyType.BET
        ]

        val win = moneyValues[
            MoneyType.WIN
        ]

        val currencies = listOfNotNull(
            balance?.currency,
            bet?.currency,
            win?.currency
        ).distinct()

        val currency =
            currencies.singleOrNull()

        val currencyConflict =
            currencies.size > 1

        val freeSpinText = ordered
            .map {
                normalize(it.text)
            }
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
            text.contains(
                "ДЕЛАЙТЕ ВАШИ СТАВКИ"
            ) ||
            text.contains(
                "PLACE YOUR BETS"
            )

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
                !currencyConflict ->
                    GameMode.NORMAL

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
                if (validCounter) {
                    remaining
                } else {
                    null
                },

            freeSpinsTotal =
                if (validCounter) {
                    total
                } else {
                    null
                },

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

    private fun getMoneyType(
        label: String
    ): MoneyType? {

        return when {

            label in balanceLabels ->
                MoneyType.BALANCE

            label in betLabels ->
                MoneyType.BET

            label in winLabels ->
                MoneyType.WIN

            else -> null
        }
    }

    private fun extractMoneyValues(
        blocks: List<TextBlock>
    ): Map<MoneyType, MoneyValue> {

        val candidates =
            mutableMapOf<
                MoneyType,
                MutableList<MoneyValue>
            >()

        for (block in blocks) {

            val lines = normalize(
                block.text
            ).lines()

            for (line in lines) {

                val labels = labelPattern
                    .findAll(line)
                    .toList()

                if (labels.isEmpty()) {
                    continue
                }

                for (index in labels.indices) {

                    val current = labels[index]

                    val type = getMoneyType(
                        current.value
                    ) ?: continue

                    val start =
                        current.range.last + 1

                    val end =
                        if (index + 1 < labels.size) {

                            labels[index + 1]
                                .range.first

                        } else {

                            line.length
                        }

                    if (start >= end) {
                        continue
                    }

                    val value = line
                        .substring(start, end)
                        .trim()
                        .trimStart(
                            ':',
                            '='
                        )
                        .trim()
                        .trimEnd('|')
                        .trim()

                    val money = parseMoney(
                        value
                    ) ?: continue

                    candidates
                        .getOrPut(type) {
                            mutableListOf()
                        }
                        .add(money)
                }
            }
        }

        val result =
            mutableMapOf<
                MoneyType,
                MoneyValue
            >()

        for ((type, values) in candidates) {

            val unique = values.distinct()

            if (unique.size == 1) {

                result[type] =
                    unique.first()
            }
        }

        return result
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
