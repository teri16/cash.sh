package dev.teriri.ledger

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDateTime

// Precompiled once; parseEntry runs on every keystroke of the input assist.
private const val calcChars = """[+\-0-9.*/×÷()（）\s]"""
private val dateBody = Regex("""^\d{1,2}[/\-]\d{1,2}\s+.*\s+\d""")
private val itemAmount = Regex("^(${calcChars}+)([^+\\-0-9.*/×÷()（）\\s].*)$")
private val trailingAmount = Regex("^(.+?)\\s+(${calcChars}+)$")
private val trailingAmountStrict = Regex("^(.+?[^0-9.*/×÷+\\-()（）])(${calcChars}+)$")
private val numericBody = Regex("${calcChars}+")
private val mixedRun = Regex("""\d\s+\D""")

// Keep divisions exact until the final TWD rounding step.
private data class Fraction(val n: BigDecimal, val d: BigDecimal = BigDecimal.ONE) {
    fun combine(op: Char, b: Fraction): Fraction = when (op) {
        '+' -> Fraction(n*b.d + b.n*d, d*b.d)
        '-' -> Fraction(n*b.d - b.n*d, d*b.d)
        '*' -> Fraction(n*b.n, d*b.d)
        else -> {
            checkInput(b.n.signum() != 0, "不能除以零")
            Fraction(n*b.d, d*b.n)
        }
    }
}

class Calculator(raw: String) {
    private val s = raw.replace('×','*').replace('÷','/').replace('（','(').replace('）',')')
    private var pos = 0
    private fun peek(): Char {
        while (s.getOrNull(pos)?.isWhitespace() == true) pos++
        return s.getOrNull(pos) ?: '#'
    }
    private fun parse(level: Int): Fraction {
        if (level == 2) {
            if (peek() == '(') {
                pos++
                val result = parse(0)
                checkInput(peek() == ')', "缺少右括號")
                pos++
                return result
            }
            peek()
            val start = pos
            while (pos < s.length && s[pos] in "0123456789.") pos++
            return Fraction(s.substring(start, pos).toBigDecimalOrNull()
                ?: throw IllegalArgumentException("金額格式錯誤"))
        }
        var a = parse(level+1)
        val ops = if (level == 0) "+-" else "*/"
        while (peek() in ops) {
            val op = s[pos++]
            a = a.combine(op, parse(level+1))
        }
        return a
    }
    private fun evaluate(): Fraction {
        pos = 0
        checkInput(s.length in 1..128, "算式長度不符")
        val value = parse(0)
        checkInput(peek() == '#' && pos == s.length, "算式有誤")
        return value
    }
    fun display(): String = evaluate().run { n.divide(d, 12, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() }
    fun amount(): Long {
        val value = evaluate()
        val rounded = value.n.divide(value.d, 0, RoundingMode.CEILING)
        checkInput(rounded.signum() > 0 && rounded <= MAX_AMOUNT.toBigDecimal(), "金額須為正數且不超過 12 位")
        return rounded.longValueExact()
    }
}

fun parseEntry(input: String, book: Book, old: Entry? = null): Entry {
    val note = input.substringAfter("//", old?.note.orEmpty()).trim()
    val main = input.substringBefore("//").trim().removePrefix("add ")
    val category = main.substringAfter('@', "").trim()
    val body = main.substringBefore('@').trim()
    checkInput(!body.contains(';') && !body.contains('；') &&
        !body.startsWith("=") && !body.startsWith("昨天") && !body.startsWith("明天") &&
        !body.startsWith("前天") && !body.startsWith("上週") &&
        !dateBody.containsMatchIn(body),
        "請檢查日期或使用分號分隔交易")
    val fields = itemAmount.matchEntire(body)
    val suffix = trailingAmount.matchEntire(body)
        ?: trailingAmountStrict.matchEntire(body)
    val (item, raw) = when {
        body.matches(numericBody) -> (old?.item ?: "") to body
        fields != null -> fields.groupValues[2].trim() to fields.groupValues[1].trim()
        suffix != null -> suffix.groupValues[1].trim() to suffix.groupValues[2].trim()
        else -> throw IllegalArgumentException("請輸入金額，例如 120 @餐飲 //午餐")
    }
    checkInput(';' !in item && '；' !in item && !item.contains(mixedRun), "請逐筆輸入")
    val income = raw.startsWith('+') || (old?.income == true && !raw.startsWith('-'))
    val expression = raw.removePrefix("+").removePrefix("-")
    checkInput(!raw.startsWith("+-"), "正負號有誤")
    val amount = Calculator(expression).amount()
    val cat = category.ifBlank {
        if (old != null && old.item == item && income == old.income) old.category else book.suggest(item, income)
    }
    return old?.copy(item=item, amount=amount, income=income, category=cat, expression=expression, note=note)
        ?: Entry(item, amount, income, cat, expression, note, LocalDateTime.now().toString(), book.settings.ledgerId)
}
