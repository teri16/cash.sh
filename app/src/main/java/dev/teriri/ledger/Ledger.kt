package dev.teriri.ledger

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.UUID

const val MAX_AMOUNT = 999_999_999_999L
fun checkInput(ok: Boolean, message: String) {
    if (!ok) throw IllegalArgumentException(message)
}

@Serializable @Entity(tableName = "ledger_settings")
data class Settings(
    val opening: Long,
    val budget: Long?,
    val limit: Long,
    val ledgerId: String = UUID.randomUUID().toString(),
    val currency: String = "TWD",
    @PrimaryKey val slot: Int = 1
)

@Serializable @Entity(tableName = "transactions")
data class Entry(
    val item: String,
    val amount: Long,
    val income: Boolean,
    val category: String,
    val expression: String,
    val note: String,
    val time: String,
    val ledgerId: String,
    val currency: String = "TWD",
    val date: String = time.take(10),
    @PrimaryKey val id: String = UUID.randomUUID().toString()
) {
    val delta get() = if (income) amount else -amount
}

@Serializable
data class Book(val settings: Settings, val entries: List<Entry> = emptyList(), val version: Int = 1,
                val aliases: Map<String,String> = emptyMap(),
                val rules: Map<String,String> = emptyMap(), val toolbar:List<String> = emptyList()) {
    val assets get() = entries.fold(settings.opening) { sum, e -> Math.addExact(sum, e.delta) }

    fun validate() {
        val s = settings
        checkInput(version == 1 && s.slot == 1 && s.currency == "TWD" &&
            s.opening in 0..MAX_AMOUNT && s.limit in 1..MAX_AMOUNT &&
            (s.budget == null || s.budget in 1..MAX_AMOUNT), "帳本設定無效")
        checkInput(toolbar.size<=availableKeys.size && toolbar.all { it in availableKeys }, "快捷列設定無效")
        checkInput(rules.all { it.key.length in 2..65 && it.value.length in 1..32 }, "分類規則無效")
        UUID.fromString(s.ledgerId)
        checkInput(aliases.size <= 100 && aliases.all { validAlias(it.key,it.value) }, "別名無效")
        checkInput(entries.size <= 500000 && entries.distinctBy { it.id }.size == entries.size, "帳目重複或過多")
        for (e in entries) {
            UUID.fromString(e.id)
            LocalDateTime.parse(e.time)
            LocalDate.parse(e.date)
            checkInput(e.ledgerId == s.ledgerId && e.currency == s.currency &&
                e.amount in 1..MAX_AMOUNT && e.item.isNotBlank() && e.item.length <= 64 &&
                e.category.isNotBlank() && e.category.length <= 32 && e.note.length <= 256 &&
                e.expression.length <= 128, "帳目格式或金額無效")
        }
        checkInput(assets >= 0, "資產不足，交易未執行")
    }

    fun summary(day: LocalDate): Summary {
        val month = YearMonth.from(day).toString()
        val rows = entries.filter { it.date.startsWith(month) }
        return Summary(assets, rows.filter { it.income }.sumOf { it.amount },
            rows.filterNot { it.income }.sumOf { it.amount },
            rows.filter { it.date == day.toString() && !it.income }.sumOf { it.amount })
    }
}

data class Summary(val assets: Long, val income: Long, val expense: Long, val today: Long)

val expenseCategories = listOf("餐飲","交通","生活","購物","娛樂","訂閱","醫療","教育","旅行","人情","其他")
val incomeCategories = listOf("薪資","獎金","利息","其他")
private val known = mapOf("早餐" to "餐飲", "午餐" to "餐飲", "晚餐" to "餐飲",
    "宵夜" to "餐飲", "飲料" to "餐飲", "咖啡" to "餐飲", "房租" to "生活",
    "加油" to "交通", "捷運" to "交通", "薪水" to "薪資")

fun Book.suggest(item: String, income: Boolean): String {
    val matches = entries.asReversed().filter { it.income == income }
    val options = if (income) incomeCategories else expenseCategories
    val prefix=if(income) "+" else "-"
    return rules[prefix+item] ?: matches.firstOrNull { it.item == item }?.category
        ?: known[item]?.takeIf { it in options }
        ?: rules.entries.filter { it.key.startsWith(prefix) && item.contains(it.key.drop(1)) }.maxByOrNull { it.key.length }?.value
        ?: matches.firstOrNull { item.contains(it.item) }?.category
        ?: known.entries.firstOrNull { it.value in options && item.contains(it.key) }?.value.orEmpty()
}
