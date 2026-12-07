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

    private data class MoneyToken(
        val value: MoneyValue,
        val start: Int,
        val end: Int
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
        "КРЕД",
        "РЕД",
        "CREDIT"
    )

    private val betLabels = listOf(
        "СТАВКА",
        "СТАВКA",
        "CTABKA",
        "ТАВКА",
        "АВКА",
        "ABKA",
        "АВК",
        "СВК",
        "1АВКЛ",
        "1АВКА",
        "СТАВК",
        "TOTAL BET",
        "BET"
    )

    private val winLabels = listOf(
        "ВЫИГРЫШ",
        "ВЫИГРЫШЬ",
        "ВЫИГРЫ",
        "ВЫИГР",
        "ВЫИГРЫШИ",
        "ЫИГРЫШ",
        "ИГРЫШ",
        "ВЫИГРЬШ",
        "ВЫИГРЬIШ",
        "ВЫПЛАТА",
        "ВЫПЛАТ",
        "TOTAL WIN",
        "WIN"
    )

    private val allLabels = (
        balanceLabels +
        betLabels +
        winLabels
    ).distinct().sortedByDescending {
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
        """(?:BYN|USD|EUR|RUB|KZT|BR|ВR|BР|ВР|[$€₽₸])"""

    // Поддержка неправильной группировки
    // цифр после OCR-распознавания.

    private val amountPattern =
        """\d+(?: +\d+)*[.,] *\d{2}"""

    private val prefixMoneyPattern = Regex(
        """($currencyPattern)\s*($amountPattern)(?!\d|[.,]\d)"""
    )

    private val suffixMoneyPattern = Regex(
        """(?<![\d., ])($amountPattern)\s*($currencyPattern)(?!\p{L})"""
    )

    private val currencyMarkerPattern = Regex(
        currencyPattern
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

    private val wordPattern = Regex(
        """[\p{L}]{5,12}"""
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

        val currencyConflict =
            currencies.size > 1

        val currency =
            currencies.singleOrNull()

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

        return when (label) {

            in balanceLabels ->
                MoneyType.BALANCE

            in betLabels ->
                MoneyType.BET

            in winLabels ->
                MoneyType.WIN

            else -> null
        }
    }

    private fun normalizeSimilarLetters(
        value: String
    ): String {

        return value
            .replace('A', 'А')
            .replace('B', 'В')
            .replace('C', 'С')
            .replace('E', 'Е')
            .replace('H', 'Н')
            .replace('K', 'К')
            .replace('M', 'М')
            .replace('O', 'О')
            .replace('P', 'Р')
            .replace('T', 'Т')
            .replace('X', 'Х')
            .replace('Y', 'У')
    }

    private fun editDistance(
        first: String,
        second: String
    ): Int {

        var previous = IntArray(
            second.length + 1
        ) {
            it
        }

        for (i in first.indices) {

            val current = IntArray(
                second.length + 1
            )

            current[0] = i + 1

            for (j in second.indices) {

                val cost =
                    if (first[i] == second[j]) {
                        0
                    } else {
                        1
                    }

                current[j + 1] = minOf(
                    current[j] + 1,
                    previous[j + 1] + 1,
                    previous[j] + cost
                )
            }

            previous = current
        }

        return previous[second.length]
    }

    private fun isWinLabel(
        value: String
    ): Boolean {

        val normalized = normalizeSimilarLetters(
            value
        )

        if (normalized in winLabels) {
            return true
        }

        if (normalized.length < 6) {
            return false
        }

        return editDistance(
            normalized,
            "ВЫИГРЫШ"
        ) <= 1 ||
            editDistance(
                normalized,
                "ВЫПЛАТА"
            ) <= 1
    }

    private fun createMoneyValue(
        amountText: String,
        currencyText: String
    ): MoneyValue? {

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

    private fun findMoneyTokens(
        line: String
    ): List<MoneyToken> {

        val tokens =
            mutableListOf<MoneyToken>()

        for (
            match in prefixMoneyPattern.findAll(line)
        ) {

            val value = createMoneyValue(
                match.groupValues[2],
                match.groupValues[1]
            ) ?: continue

            tokens.add(
                MoneyToken(
                    value = value,
                    start = match.range.first,
                    end = match.range.last + 1
                )
            )
        }

        for (
            match in suffixMoneyPattern.findAll(line)
        ) {

            val start = match.range.first
            val end = match.range.last + 1

            val overlaps = tokens.any {
                start < it.end &&
                    end > it.start
            }

            if (overlaps) {
                continue
            }

            val value = createMoneyValue(
                match.groupValues[1],
                match.groupValues[2]
            ) ?: continue

            tokens.add(
                MoneyToken(
                    value = value,
                    start = start,
                    end = end
                )
            )
        }

        return tokens.sortedBy {
            it.start
        }
    }

    private fun extractMoneyValues(
        blocks: List<TextBlock>
    ): Map<MoneyType, MoneyValue> {

        val candidates = mutableMapOf<
            MoneyType,
            MutableList<MoneyValue>
        >()

        val lines = blocks.flatMap {
            normalize(it.text).lines()
        }

        fun addCandidate(
            type: MoneyType,
            value: MoneyValue
        ) {

            if (
                type == MoneyType.BET &&
                value.amount <= BigDecimal.ZERO
            ) {
                return
            }

            candidates
                .getOrPut(type) {
                    mutableListOf()
                }
                .add(value)
        }

        // Распознавание по известным подписям.

        for (line in lines) {

            val tokens = findMoneyTokens(line)

            if (tokens.isEmpty()) {
                continue
            }

            val labels = labelPattern
                .findAll(line)
                .toList()

            for (index in labels.indices) {

                val label = labels[index]

                val type = getMoneyType(
                    label.value
                ) ?: continue

                val start =
                    label.range.last + 1

                val end =
                    if (index + 1 < labels.size) {
                        labels[index + 1].range.first
                    } else {
                        line.length
                    }

                val matching = tokens.filter {
                    it.start >= start &&
                        it.end <= end
                }

                if (matching.size != 1) {
                    continue
                }

                val token = matching.first()

                val gap = line.substring(
                    start,
                    token.start
                )

                val cleanGap = gap.trim(
                    ' ',
                    ':',
                    '=',
                    '|',
                    '-',
                    '—'
                )

                if (cleanGap.isNotEmpty()) {
                    continue
                }

                addCandidate(
                    type,
                    token.value
                )
            }
        }

        // Восстановление пары баланс/ставка.

        for (line in lines) {

            val tokens = findMoneyTokens(line)

            if (tokens.size != 2) {
                continue
            }

            val markers = currencyMarkerPattern
                .findAll(line)
                .count()

            if (markers != 2) {
                continue
            }

            val first = tokens[0]
            val second = tokens[1]

            if (
                first.value.currency !=
                second.value.currency
            ) {
                continue
            }

            if (
                second.value.amount <=
                BigDecimal.ZERO
            ) {
                continue
            }

            val between = line.substring(
                first.end,
                second.start
            )

            val labels = labelPattern
                .findAll(between)
                .toList()

            val hasBetLabel = labels.any {
                getMoneyType(it.value) ==
                    MoneyType.BET
            }

            val hasOtherLabel = labels.any {
                getMoneyType(it.value) !=
                    MoneyType.BET
            }

            if (
                !hasBetLabel ||
                hasOtherLabel
            ) {
                continue
            }

            val before = line.substring(
                0,
                first.start
            )

            val beforeLabels = labelPattern
                .findAll(before)
                .toList()

            val conflictingLabel =
                beforeLabels.any {

                    val type =
                        getMoneyType(it.value)

                    type == MoneyType.WIN ||
                        type == MoneyType.BET
                }

            if (conflictingLabel) {
                continue
            }

            if (
                before.contains("КУПИТЬ") ||
                before.contains("BUY")
            ) {
                continue
            }

            addCandidate(
                MoneyType.BALANCE,
                first.value
            )

            addCandidate(
                MoneyType.BET,
                second.value
            )
        }

        // Дополнительное распознавание
        // поврежденной подписи выигрыша.

        for (line in lines) {

            if (
                line.contains("КУПИТЬ") ||
                line.contains("BUY") ||
                line.contains("СТАВКИ")
            ) {
                continue
            }

            val tokens = findMoneyTokens(line)

            if (tokens.size != 1) {
                continue
            }

            if (
                currencyMarkerPattern
                    .findAll(line)
                    .count() != 1
            ) {
                continue
            }

            val token = tokens.first()

            val labels = labelPattern
                .findAll(line)
                .toList()

            if (
                labels.any {
                    val type = getMoneyType(
                        it.value
                    )

                    type == MoneyType.BALANCE ||
                        type == MoneyType.BET
                }
            ) {
                continue
            }

            val before = line.substring(
                0,
                token.start
            )

            val words = wordPattern
                .findAll(before)
                .toList()

            val lastWord =
                words.lastOrNull()
                    ?: continue

            if (!isWinLabel(lastWord.value)) {
                continue
            }

            val gap = before.substring(
                lastWord.range.last + 1
            ).trim(
                ' ',
                ':',
                '=',
                '|',
                '-',
                '—'
            )

            if (gap.isNotEmpty()) {
                continue
            }

            addCandidate(
                MoneyType.WIN,
                token.value
            )
        }

        // Противоречивые значения
        // не принимаются.

        val result =
            mutableMapOf<MoneyType, MoneyValue>()

        for ((type, values) in candidates) {

            val unique = values.distinct()

            if (unique.size == 1) {
                result[type] = unique.first()
            }
        }

        return result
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
