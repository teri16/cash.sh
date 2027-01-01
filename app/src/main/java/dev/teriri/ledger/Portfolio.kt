package dev.teriri.ledger

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
data class Valuation(val debt:Boolean,val name:String,val date:String,val amount:Long) {
    val key get()=Triple(debt,name,date)
    val type get()=if(debt) "負債" else "投資"
    fun validate() {
        checkInput(name.isNotBlank() && name==name.trim() && name.length<=32 &&
            name.none { it.isISOControl() || it==';' || it=='；' },"名稱限 1～32 字，不可含分號或換行")
        checkInput(amount in 0..MAX_AMOUNT,"餘額須為 0 到 12 位整數")
        checkInput(date.length==10 && LocalDate.parse(date).toString()==date,"估值日期無效")
    }
}

// 分頁與類型列只建一次；PortfolioPanel 按鍵重組不再配置。
private val portfolioKinds=listOf(false,true)
private val pagerChips=listOf("Prev","Next")
// 類型按鈕兩態標籤與金額欄標題只建一次；名稱、金額欄按鍵不再串接。
private val kindLabels=listOf(listOf("投資","負債"),listOf("✓ 投資","✓ 負債"))
private val valueTitles=listOf("目前市值","未償餘額")

class Portfolio(val latest:List<Valuation>) {
    val investments:Long
    val debts:Long
    init {
        // Single pass accumulates investment market value and outstanding debts.
        var inv=0L; var dbt=0L
        for(v in latest) if(v.debt) dbt+=v.amount else inv+=v.amount
        investments=inv; debts=dbt
    }
    val active get()=investments!=0L || debts!=0L
    fun net(balance:Long)=Math.subtractExact(Math.addExact(balance,investments),debts)
    fun summary(balance:Long)="帳本餘額 "+balance.money()+"\n投資市值 "+investments.money()+
        "\n未償負債 "+debts.money()+"\n淨資產 "+net(balance).money()
}

fun Finance.portfolio(asOf:String?=null):Portfolio {
    val latest=linkedMapOf<Pair<Boolean,String>,Valuation>()
    for(v in valuations) {
        if(asOf!=null && v.date>asOf) continue
        val key=v.debt to v.name
        if((latest[key]?.date ?: "")<v.date) latest[key]=v
    }
    return Portfolio(latest.values.toList())
}

fun Finance.revalue(value:Valuation,expected:Valuation?):Finance {
    value.validate()
    val previous=portfolio().latest.find { it.debt==value.debt && it.name==value.name }
    checkInput(previous==expected,"餘額已變更，請重新核對")
    checkInput(previous==null || previous.date<=value.date,"已有較新估值，請核對帳務日期")
    checkInput(value.amount!=0L || previous!=null,"找不到要結清的項目")
    val updated=valuations.filterNot { it.key==value.key }+value
    checkInput(updated.size<=5000,"估值紀錄已達 5000 筆")
    return copy(valuations=updated)
}

fun CashModel.reviewValue(book:Book,debt:Boolean,name:String,raw:String) {
    val amount=raw.trim().toLongOrNull()
    checkInput(amount!=null && amount in 0..MAX_AMOUNT,"餘額須為 0 到 12 位整數")
    val v=Valuation(debt,name.trim(),day.toString(),requireNotNull(amount))
    val previous=book.finance.portfolio().latest.find { it.debt==debt && it.name==v.name }
    val next=book.finance.revalue(v,previous)
    val note=if(previous?.date==v.date) "\n將取代同日估值" else ""
    ask("確認"+v.type+"餘額",v.name+"  "+(previous?.amount ?: 0L).money()+" → "+v.amount.money()+
        note+"\n淨資產 "+next.portfolio().net(book.assets).money()+"\n不變更帳本餘額、收支或預算") {
        change("✓ 已更新"+v.type+" · "+v.name+" "+v.amount.money()) {
            checkInput(it.settings.ledgerId==book.settings.ledgerId,"帳本已變更")
            it.copy(finance=it.finance.revalue(v,previous))
        }
    }
}

@Composable
fun PortfolioPanel(vm:CashModel,book:Book) {
    val positions=remember(book) { book.finance.portfolio() }
    val balance=remember(book) { book.assets }
    var debt by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var page by remember(debt) { mutableIntStateOf(0) }
    // 摘要字串與清單只在 positions、debt 或餘額變動時重建；名稱與金額欄按鍵不再觸發重算。
    val summaryText=remember(positions,balance) { positions.summary(balance) }
    val rows=remember(positions,debt) { positions.latest.filter { it.debt==debt && it.amount>0 } }
    Label(summaryText,mint)
    Label("僅填帳本外的市值或未償餘額。若帳本已計入，請先校正，避免重複。",muted,13)
    Row {
        portfolioKinds.forEachIndexed { i,kind ->
            TextButton(onClick={ debt=kind; name=""; value=""; vm.error="" }) {
                Text(kindLabels[if(debt) 1 else 0][i])
            }
        }
    }
    Field("名稱",name) { name=it.take(33) }
    Field(valueTitles[if(debt) 1 else 0],value,true) { value=it }
    Label("輸入最新總額，非增減額。相同名稱同日更新會取代舊值，填 0 結清。",muted,13)
    Button(enabled=!vm.busy && name.isNotBlank() && value.isNotBlank(),onClick={
        try { vm.error=""; vm.reviewValue(book,debt,name,value) }
        catch(e:IllegalArgumentException) { vm.error=e.message.orEmpty() }
    }) { Text("Review") }
    if(rows.isEmpty()) Label("尚無未結清項目",muted)
    // 分頁列與標籤字串只在清單或換頁時重建；名稱、金額欄按鍵不再重新格式化。
    val pageRows=remember(rows,page) { rows.drop(page*8).take(8).map { it to (it.name+"  "+it.amount.money()+" · "+it.date) } }
    pageRows.forEach { (v,label) ->
        TextButton(onClick={name=v.name; value=v.amount.toString()}) { Text(label) }
    }
    if(rows.size>8) Chips(pagerChips) { page=(page+if(it=="Prev") -1 else 1).coerceIn(0,rows.lastIndex/8) }
}
