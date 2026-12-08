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

    private enum class MoneyType {
        BALANCE,
        BET,
        WIN
    }

    private data class MoneyValue(
        val amount: BigDecimal,
        val currency: String
    )

    private data class MoneyToken(
        val value: MoneyValue,
        val start: Int,
        val end: Int
    )

    private data class Label(
        val type: MoneyType,
        val start: Int,
        val end: Int
    )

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

    private val labelTypes =
        mutableMapOf<String, MoneyType>().apply {

            balanceLabels.forEach {
                put(it, MoneyType.BALANCE)
            }

            betLabels.forEach {
                put(it, MoneyType.BET)
            }

            winLabels.forEach {
                put(it, MoneyType.WIN)
            }
        }

    private val labelPattern = Regex(
        "(?<![\\p{L}\\p{N}])(?:" +
            labelTypes.keys
                .sortedByDescending { it.length }
                .joinToString("|") {
                    Regex.escape(it)
                } +
            ")(?!\\p{L})"
    )

    private val currencyPattern =
        """(?:[$€₽₸]|(?<!\p{L})(?:BYN|USD|EUR|RUB|KZT|BR|BP|ВR|ВP|BР|ВР)(?!\p{L}))"""

    private val amountPattern =
        """(?:\d{1,3}(?: \d{3})+|\d+)[.,] *\d{2}"""

    private val recoveredAmountPattern =
        """(?:\d{1,3}(?: \d{3})*|\d+) \d{2}"""

    private val prefixPattern = Regex(
        """($currencyPattern)\s*($amountPattern)(?!\d|[.,]\d)"""
    )

    private val suffixPattern = Regex(
        """(?<![\d., ])($amountPattern)\s*($currencyPattern)"""
    )

    private val recoveredPrefixPattern = Regex(
        """($currencyPattern)\s*($recoveredAmountPattern)(?![\d.,]|\s+\d)"""
    )

    private val currencyMarkerPattern =
        Regex(currencyPattern)

    private val spacesPattern =
        Regex("""[ \t]+""")

    private val wordPattern =
        Regex("""[\p{L}\d]{5,12}""")

    private val strictAmountPattern =
        Regex("""\d+\.\d{2}""")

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
        """(?<!\d)(\d{1,3})\s*(?:/|OF|ИЗ)\s*(\d{1,3})(?!\d)"""
    )

    private val extraPattern = Regex(
        """\+\s*(\d{1,3})(?!\d)"""
    )

    private val multiplierPatterns = listOf(
        Regex(
            """(?i)(?:^|[^\p{L}\d.,])(?:X|Х|×)\s*(\d{1,5})(?![\d.,])"""
        ),
        Regex(
            """(?i)(?:^|[^\p{L}\d.,])(\d{1,5})\s*(?:X|Х|×)(?![\p{L}\d])"""
        )
    )

    private val scatterPatterns = listOf(
        Regex(
            """(?i)(?:SCATTER|СКАТТЕР|СКАТЕР)\s*[:xх-]?\s*(\d{1,2})(?!\d)"""
        ),
        Regex(
            """(?i)(?<!\d)(\d{1,2})\s*(?:SCATTER|СКАТТЕР|СКАТЕР)"""
        )
    )

    private val cascadePatterns = listOf(
        Regex(
            """(?i)(?:CASCADE|КАСКАД|КАСКАДОВ|ПАДЕНИЙ|ПАДЕНИЕ)\s*[:xх-]?\s*(\d{1,2})(?!\d)"""
        ),
        Regex(
            """(?i)(?<!\d)(\d{1,2})\s*(?:CASCADE|КАСКАД|КАСКАДОВ|ПАДЕНИЙ|ПАДЕНИЕ)"""
        )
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

        val money = extractMoneyValues(ordered)

        val balance = money[MoneyType.BALANCE]
        val bet = money[MoneyType.BET]
        val win = money[MoneyType.WIN]

        val currencies = listOfNotNull(
            balance?.currency,
            bet?.currency,
            win?.currency
        ).distinct()

        val currencyConflict =
            currencies.size > 1

        val currency =
            currencies.singleOrNull()

        val freeSpinLines = ordered
            .flatMap {
                normalize(it.text).lines()
            }
            .filter { line ->

                freeSpinLabels.any {
                    line.contains(it)
                } && !isPurchaseText(line)
            }

        val validFractions = freeSpinLines
            .flatMap { line ->

                fractionPattern.findAll(line)
                    .mapNotNull { match ->

                        val remaining =
                            match.groupValues[1]
                                .toIntOrNull()

                        val total =
                            match.groupValues[2]
                                .toIntOrNull()

                        if (
                            remaining != null &&
                            total != null &&
                            total > 0 &&
                            remaining in 0..total
                        ) {
                            remaining to total
                        } else {
                            null
                        }

                    }.toList()

            }.distinct()

        val counter =
            validFractions.singleOrNull()

        val remaining = counter?.first
        val total = counter?.second

        val freeSpinText =
            freeSpinLines.joinToString("\n")

        val extra = if (counter != null) {

            extraPattern.findAll(freeSpinText)
                .mapNotNull {
                    it.groupValues[1].toIntOrNull()
                }
                .filter {
                    it in 1..100
                }
                .distinct()
                .toList()
                .singleOrNull()

        } else {

            null
        }

        val normalStatus =
            text.contains("ДЕЛАЙТЕ ВАШИ СТАВКИ") ||
            text.contains("PLACE YOUR BETS") ||
            text.contains("НАЖМИТЕ, ЧТОБЫ ОСТАНОВИТЬ") ||
            text.contains("НАЖМИТЕ ЧТОБЫ ОСТАНОВИТЬ") ||
            text.contains("PRESS TO STOP") ||
            text.contains("CLICK TO STOP")

        val mode = when {

            counter != null &&
                (
                    freeSpinText.contains("SUPER") ||
                    freeSpinText.contains("СУПЕР")
                ) -> GameMode.SUPER_BONUS

            counter != null ->
                GameMode.BONUS

            normalStatus ->
                GameMode.NORMAL

            else ->
                GameMode.UNKNOWN
        }

        val gameText = ordered
            .flatMap {
                normalize(it.text).lines()
            }
            .filterNot {
                isPurchaseText(it)
            }
            .joinToString("\n")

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

            freeSpinsRemaining = remaining,

            freeSpinsTotal = total,

            extraFreeSpins = extra,

            multipliers = extractNumbers(
                gameText,
                multiplierPatterns,
                2,
                10000
            ),

            scatterCount = extractNumbers(
                gameText,
                scatterPatterns,
                1,
                20
            ).singleOrNull(),

            cascades = extractNumbers(
                gameText,
                cascadePatterns,
                1,
                50
            ).singleOrNull(),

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
            .replace(spacesPattern, " ")
            .trim()
    }

    private fun isPurchaseText(
        text: String
    ): Boolean {

        return text.contains("КУПИТЬ") ||
            text.contains("ПОКУПКА") ||
            text.contains("BUY") ||
            text.contains("PURCHASE")
    }

    private fun normalizeCurrency(
        value: String
    ): String? {

        return when (value) {

            "BYN", "BR", "BP",
            "ВR", "ВP", "BР", "ВР" ->
                "BYN"

            "USD", "$" ->
                "USD"

            "EUR", "€" ->
                "EUR"

            "RUB", "₽" ->
                "RUB"

            "KZT", "₸" ->
                "KZT"

            else ->
                null
        }
    }

    private fun createMoneyValue(
        amountText: String,
        currencyText: String,
        recovered: Boolean = false
    ): MoneyValue? {

        val currency =
            normalizeCurrency(currencyText)
                ?: return null

        val clean =
            normalize(amountText)

        val normalizedAmount =
            if (recovered) {

                val groups = clean.split(" ")

                if (
                    groups.size < 2 ||
                    groups.last().length != 2
                ) {
                    return null
                }

                val whole = groups.dropLast(1)

                if (
                    whole.size > 1 &&
                    (
                        whole.first().length !in 1..3 ||
                        whole.drop(1).any {
                            it.length != 3
                        }
                    )
                ) {
                    return null
                }

                whole.joinToString("") +
                    "." +
                    groups.last()

            } else {

                clean
                    .replace(" ", "")
                    .replace(',', '.')
            }

        if (
            !strictAmountPattern.matches(
                normalizedAmount
            )
        ) {
            return null
        }

        val amount =
            normalizedAmount.toBigDecimalOrNull()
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

        fun addToken(
            value: MoneyValue,
            start: Int,
            end: Int
        ) {

            if (
                tokens.any {
                    start < it.end &&
                        end > it.start
                }
            ) {
                return
            }

            tokens.add(
                MoneyToken(
                    value = value,
                    start = start,
                    end = end
                )
            )
        }

        for (match in prefixPattern.findAll(line)) {

            val value = createMoneyValue(
                match.groupValues[2],
                match.groupValues[1]
            ) ?: continue

            addToken(
                value,
                match.range.first,
                match.range.last + 1
            )
        }

        for (
            match in recoveredPrefixPattern.findAll(line)
        ) {

            val value = createMoneyValue(
                match.groupValues[2],
                match.groupValues[1],
                recovered = true
            ) ?: continue

            addToken(
                value,
                match.range.first,
                match.range.last + 1
            )
        }

        for (match in suffixPattern.findAll(line)) {

            val value = createMoneyValue(
                match.groupValues[1],
                match.groupValues[2]
            ) ?: continue

            addToken(
                value,
                match.range.first,
                match.range.last + 1
            )
        }

        return tokens.sortedBy {
            it.start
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

        var previous =
            IntArray(second.length + 1) {
                it
            }

        for (i in first.indices) {

            val current =
                IntArray(second.length + 1)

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

    private fun findLabels(
        line: String
    ): List<Label> {

        val result =
            mutableListOf<Label>()

        for (match in labelPattern.findAll(line)) {

            val type =
                labelTypes[match.value]
                    ?: continue

            result.add(
                Label(
                    type,
                    match.range.first,
                    match.range.last + 1
                )
            )
        }

        for (match in wordPattern.findAll(line)) {

            val start = match.range.first
            val end = match.range.last + 1

            if (
                result.any {
                    start < it.end &&
                        end > it.start
                }
            ) {
                continue
            }

            var word =
                normalizeSimilarLetters(match.value)

            if (word.endsWith("1")) {
                word = word.dropLast(1) + "Ш"
            }

            val type = when {

                word == "СТАВКА" ||
                    (
                        word.length >= 5 &&
                        editDistance(
                            word,
                            "СТАВКА"
                        ) <= 1
                    ) -> MoneyType.BET

                word == "БАЛАНС" ||
                    word == "КРЕДИТ" ||
                    (
                        word.length >= 5 &&
                        editDistance(
                            word,
                            "БАЛАНС"
                        ) <= 1
                    ) -> MoneyType.BALANCE

                word.length >= 6 &&
                    (
                        editDistance(
                            word,
                            "ВЫИГРЫШ"
                        ) <= 1 ||
                        editDistance(
                            word,
                            "ВЫПЛАТА"
                        ) <= 1
                    ) -> MoneyType.WIN

                else -> null
            }

            if (type != null) {

                result.add(
                    Label(
                        type,
                        start,
                        end
                    )
                )
            }
        }

        return result.sortedBy {
            it.start
        }
    }

    // VERSION 67
    //
    // Проверяем геометрию полной
    // финансовой области OcrEngine.
    //
    // FINANCE:
    // left   = 0.02
    // top    = 0.775
    // right  = 0.98
    // bottom = 0.803
    //
    // Резервное распознавание без подписей
    // разрешено только для этой области.

    private fun isFinanceRow(
        bounds: Rect
    ): Boolean {

        val width = bounds.width()
        val height = bounds.height()

        if (
            width <= 0 ||
            height <= 0
        ) {
            return false
        }

        val estimatedScreenWidth =
            bounds.right.toDouble() / 0.98

        val estimatedScreenHeight =
            bounds.bottom.toDouble() / 0.803

        if (
            estimatedScreenWidth <= 0.0 ||
            estimatedScreenHeight <= 0.0
        ) {
            return false
        }

        val leftRatio =
            bounds.left / estimatedScreenWidth

        val topRatio =
            bounds.top / estimatedScreenHeight

        val widthRatio =
            width / estimatedScreenWidth

        val heightRatio =
            height / estimatedScreenHeight

        val screenRatio =
            estimatedScreenHeight /
                estimatedScreenWidth

        return leftRatio in 0.015..0.025 &&
            topRatio in 0.770..0.780 &&
            widthRatio in 0.950..0.970 &&
            heightRatio in 0.024..0.032 &&
            screenRatio in 1.5..3.0
    }

    private fun sameMoney(
        first: MoneyValue,
        second: MoneyValue
    ): Boolean {

        return first.currency == second.currency &&
            first.amount.compareTo(
                second.amount
            ) == 0
    }

    private fun uniqueMoney(
        values: List<MoneyValue>
    ): List<MoneyValue> {

        return values.distinctBy {

            it.currency + ":" +
                it.amount
                    .stripTrailingZeros()
                    .toPlainString()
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

        val regionalPairs =
            mutableListOf<
                Pair<MoneyValue, MoneyValue>
            >()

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

        for (block in blocks) {

            val financeRow =
                isFinanceRow(block.bounds)

            val lines =
                normalize(block.text).lines()

            for (line in lines) {

                if (
                    line.isBlank() ||
                    isPurchaseText(line)
                ) {
                    continue
                }

                val tokens =
                    findMoneyTokens(line)

                if (tokens.isEmpty()) {
                    continue
                }

                val labels =
                    findLabels(line)

                // Основной алгоритм:
                // распознавание по подписям.

                for (index in labels.indices) {

                    val label =
                        labels[index]

                    val end =
                        if (
                            index + 1 < labels.size
                        ) {

                            labels[index + 1].start

                        } else {

                            line.length
                        }

                    val matching = tokens.filter {

                        it.start >= label.end &&
                            it.end <= end
                    }

                    if (matching.size != 1) {
                        continue
                    }

                    val token =
                        matching.first()

                    val gap = line.substring(
                        label.end,
                        token.start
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
                        label.type,
                        token.value
                    )
                }

                // Для пары баланс / ставка
                // нужны ровно две денежные суммы.

                if (tokens.size != 2) {
                    continue
                }

                val markers =
                    currencyMarkerPattern
                        .findAll(line)
                        .count()

                if (markers != 2) {
                    continue
                }

                val first = tokens[0]
                val second = tokens[1]

                if (
                    first.value.currency !=
                        second.value.currency ||
                    second.value.amount <=
                        BigDecimal.ZERO
                ) {
                    continue
                }

                val before =
                    line.substring(
                        0,
                        first.start
                    )

                val between =
                    line.substring(
                        first.end,
                        second.start
                    )

                val after =
                    line.substring(second.end)

                val beforeLabels =
                    findLabels(before)

                val betweenLabels =
                    findLabels(between)

                val afterLabels =
                    findLabels(after)

                if (
                    beforeLabels.any {
                        it.type == MoneyType.WIN ||
                            it.type == MoneyType.BET
                    }
                ) {
                    continue
                }

                if (
                    betweenLabels.any {
                        it.type != MoneyType.BET
                    }
                ) {
                    continue
                }

                if (afterLabels.isNotEmpty()) {
                    continue
                }

                val hasBetLabel =
                    betweenLabels.any {
                        it.type == MoneyType.BET
                    }

                val hasBalanceLabel =
                    beforeLabels.any {
                        it.type == MoneyType.BALANCE
                    }

                // Сохраняем старый алгоритм,
                // если есть хотя бы одна подпись.

                if (
                    hasBetLabel ||
                    hasBalanceLabel
                ) {

                    addCandidate(
                        MoneyType.BALANCE,
                        first.value
                    )

                    addCandidate(
                        MoneyType.BET,
                        second.value
                    )

                    continue
                }

                // Новый резервный алгоритм V67.
                //
                // Обе подписи могут быть
                // повреждены OCR.
                //
                // Принимаем пару только
                // из полной финансовой строки.

                if (!financeRow) {
                    continue
                }

                // Для резервного распознавания
                // используем только суммы
                // с явным десятичным разделителем.
                //
                // Не восстанавливаем пропущенные
                // точки или запятые без подписей.

                val firstText =
                    line.substring(
                        first.start,
                        first.end
                    )

                val secondText =
                    line.substring(
                        second.start,
                        second.end
                    )

                val firstExplicit =
                    firstText.contains('.') ||
                        firstText.contains(',')

                val secondExplicit =
                    secondText.contains('.') ||
                        secondText.contains(',')

                if (
                    !firstExplicit ||
                    !secondExplicit
                ) {
                    continue
                }

                // Не принимаем отрицательные
                // или явно неоднозначные суммы.

                if (
                    before.trimEnd().endsWith("-") ||
                    before.trimEnd().endsWith("−") ||
                    between.trimEnd().endsWith("-") ||
                    between.trimEnd().endsWith("−")
                ) {
                    continue
                }

                // После ставки не должно быть
                // дополнительных числовых значений.

                if (after.any { it.isDigit() }) {
                    continue
                }

                regionalPairs.add(
                    first.value to second.value
                )
            }
        }

        // Резервная пара должна быть единственной.
        // Несогласованные данные не подставляем.

        val uniquePairs =
            regionalPairs.distinctBy { pair ->

                pair.first.currency + ":" +
                    pair.first.amount
                        .stripTrailingZeros()
                        .toPlainString() + ":" +
                    pair.second.currency + ":" +
                    pair.second.amount
                        .stripTrailingZeros()
                        .toPlainString()
            }

        val regionalPair =
            uniquePairs.singleOrNull()

        if (regionalPair != null) {

            val regionalBalance =
                regionalPair.first

            val regionalBet =
                regionalPair.second

            val knownBalances =
                candidates[MoneyType.BALANCE]
                    .orEmpty()

            val knownBets =
                candidates[MoneyType.BET]
                    .orEmpty()

            val knownWins =
                candidates[MoneyType.WIN]
                    .orEmpty()

            val balanceAgrees =
                knownBalances.all {

                    sameMoney(
                        it,
                        regionalBalance
                    )
                }

            val betAgrees =
                knownBets.all {

                    sameMoney(
                        it,
                        regionalBet
                    )
                }

            val currencyAgrees =
                knownWins.all {

                    it.currency ==
                        regionalBalance.currency
                }

            if (
                balanceAgrees &&
                betAgrees &&
                currencyAgrees
            ) {

                addCandidate(
                    MoneyType.BALANCE,
                    regionalBalance
                )

                addCandidate(
                    MoneyType.BET,
                    regionalBet
                )
            }
        }

        // Финальная проверка.
        //
        // Если несколько источников дают
        // разные значения, поле остаётся null.

        val result =
            mutableMapOf<
                MoneyType,
                MoneyValue
            >()

        for ((type, values) in candidates) {

            val unique =
                uniqueMoney(values)

            if (unique.size == 1) {

                result[type] =
                    unique.first()
            }
        }

        return result
    }

    private fun extractNumbers(
        text: String,
        patterns: List<Regex>,
        min: Int,
        max: Int
    ): List<Int> {

        val values =
            linkedSetOf<Int>()

        for (pattern in patterns) {

            for (match in pattern.findAll(text)) {

                val value =
                    match.groupValues
                        .getOrNull(1)
                        ?.toIntOrNull()
                        ?: continue

                if (value in min..max) {
                    values.add(value)
                }
            }
        }

        return values.toList()
    }
}
