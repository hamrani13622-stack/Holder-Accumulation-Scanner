
package ir.crypto.holderaccumulation

import android.app.Activity
import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var chainSpinner: Spinner
    private lateinit var addressInput: EditText
    private lateinit var scanButton: Button
    private lateinit var resultText: TextView
    private lateinit var historyDb: HistoryDb

    private val chains = listOf("Ethereum", "BNB Chain", "Arbitrum", "Base")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        historyDb = HistoryDb(this)
        buildScreen()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 24)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            textDirection = View.TEXT_DIRECTION_RTL
            setBackgroundColor(0xFFF5F7FA.toInt())
        }

        val title = TextView(this).apply {
            text = "اسکنر هوشمند انباشت هولدرها"
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF14213D.toInt())
            gravity = Gravity.RIGHT
        }

        content.addView(title)
        content.addView(label("تحلیل هولدرها، کیف پول‌های بزرگ و روند تغییر موجودی"))
        content.addView(label("شبکه"))

        chainSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                chains
            )
        }

        content.addView(chainSpinner)
        content.addView(label("آدرس قرارداد توکن"))

        addressInput = EditText(this).apply {
            hint = "0x..."
            setSingleLine(true)
            textSize = 15f
            setTextDirection(View.TEXT_DIRECTION_LTR)
            gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            setPadding(14, 12, 14, 12)
            setBackgroundColor(0xFFFFFFFF.toInt())
        }

        content.addView(addressInput)

        content.addView(
            label(
                "در نسخه اول آدرس قرارداد لازم است؛ نمادهایی مثل ARB به‌تنهایی کافی نیستند، چون ممکن است چند توکن هم‌نام وجود داشته باشد."
            )
        )

        scanButton = Button(this).apply {
            text = "شروع اسکن"
            setOnClickListener { startScan() }
        }

        content.addView(scanButton)

        resultText = TextView(this).apply {
            text = "گزارش اسکن در این قسمت نمایش داده می‌شود."
            textSize = 14f
            setTextColor(0xFF1F2937.toInt())
            gravity = Gravity.RIGHT
            setPadding(14, 18, 14, 18)
            setBackgroundColor(0xFFFFFFFF.toInt())
        }

        val resultParams = LinearLayout.LayoutParams(-1, -2)
        resultParams.topMargin = 18
        content.addView(resultText, resultParams)

        content.addView(
            label(
                "منابع داده: Ethplorer / Binplorer / Blockscout. تاریخچه از اولین اسکن روی همین گوشی ذخیره می‌شود."
            )
        )

        scroll.addView(content)
        setContentView(scroll)
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(0xFF526071.toInt())
        gravity = Gravity.RIGHT
        setPadding(0, 10, 0, 8)
    }

    private fun startScan() {
        val address = addressInput.text.toString().trim()

        if (!address.matches(Regex("^0x[a-fA-F0-9]{40}$"))) {
            addressInput.error = "آدرس قرارداد معتبر EVM وارد کنید"
            return
        }

        val chain = chains[chainSpinner.selectedItemPosition]

        scanButton.isEnabled = false
        resultText.text = "در حال دریافت اطلاعات از شبکه و سرویس‌های داده..."

        worker.execute {
            try {
                val previous = historyDb.latest(chain, address)
                val token = HolderScanner.scan(chain, address)

                historyDb.save(token)

                val report = AccumulationAnalyzer.createReport(token, previous)

                runOnUiThread {
                    resultText.text = report
                    scanButton.isEnabled = true
                }

            } catch (e: Exception) {
                runOnUiThread {
                    resultText.text =
                        "خطا در اسکن:\n${e.message ?: "خطای نامشخص"}\n\nممکن است سرویس داده موقتاً در دسترس نباشد یا آدرس قرارداد در شبکه انتخاب‌شده وجود نداشته باشد."

                    scanButton.isEnabled = true
                }
            }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}

data class Holder(
    val address: String,
    val balance: BigDecimal,
    val isContract: Boolean = false,
    val label: String = ""
)

data class TokenSnapshot(
    val chain: String,
    val address: String,
    val name: String,
    val symbol: String,
    val decimals: Int,
    val holderCount: Long,
    val totalSupply: BigDecimal,
    val holders: List<Holder>,
    val source: String,
    val timestamp: Long = System.currentTimeMillis()
)

object HolderScanner {

    fun scan(chain: String, address: String): TokenSnapshot =
        when (chain) {
            "Ethereum" ->
                scanEthplorer(chain, address, "https://api.ethplorer.io")

            "BNB Chain" ->
                scanEthplorer(chain, address, "https://api.binplorer.com")

            "Arbitrum" ->
                scanBlockscout(chain, address, "https://arbitrum.blockscout.com")

            "Base" ->
                scanBlockscout(chain, address, "https://base.blockscout.com")

            else -> error("شبکه پشتیبانی نمی‌شود")
        }

    private fun scanEthplorer(
        chain: String,
        address: String,
        base: String
    ): TokenSnapshot {

        val info = HttpJson.get("$base/getTokenInfo/$address?apiKey=freekey")

        if (info.has("error")) {
            error(info.optString("error", "سرویس اطلاعات توکن خطا داد"))
        }

        val decimals = info.optInt("decimals", 18).coerceIn(0, 36)
        val supply = rawToDecimal(info.optString("totalSupply", "0"), decimals)
        val holderCount = info.optLong("holdersCount", 0L)

        val holderJson = HttpJson.get(
            "$base/getTopTokenHolders/$address?apiKey=freekey&limit=100"
        )

        val arr = holderJson.optJSONArray("holders")
            ?: error("فهرست هولدرها از سرویس دریافت نشد")

        val holders = mutableListOf<Holder>()

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val wallet = item.optString("address")
            val raw = item.optString("rawBalance", "")

            val balance =
                if (raw.isNotBlank()) {
                    rawToDecimal(raw, decimals)
                } else {
                    BigDecimal(item.optString("balance", "0"))
                }

            if (wallet.isNotBlank()) {
                holders.add(Holder(wallet, balance))
            }
        }

        return TokenSnapshot(
            chain,
            address,
            info.optString("name", "Unknown"),
            info.optString("symbol", "TOKEN"),
            decimals,
            holderCount,
            supply,
            holders,
            if (chain == "Ethereum") "Ethplorer" else "Binplorer"
        )
    }

    private fun scanBlockscout(
        chain: String,
        address: String,
        base: String
    ): TokenSnapshot {

        val info = HttpJson.get("$base/api/v2/tokens/$address")

        val decimals = info.optString("decimals", "18")
            .toIntOrNull()?.coerceIn(0, 36) ?: 18

        val supply = rawToDecimal(
            info.optString("total_supply", "0"),
            decimals
        )

        var holderCount = info.optString("holders_count", "0")
            .toLongOrNull() ?: 0L

        if (holderCount == 0L) {
            try {
                val counters = HttpJson.get(
                    "$base/api/v2/tokens/$address/counters"
                )

                holderCount = counters.optString(
                    "token_holders_count", "0"
                ).toLongOrNull() ?: 0L

            } catch (_: Exception) {
            }
        }

        val holderJson = HttpJson.get(
            "$base/api/v2/tokens/$address/holders?items_count=100"
        )

        val arr = holderJson.optJSONArray("items")
            ?: error("فهرست هولدرها از Blockscout دریافت نشد")

        val holders = mutableListOf<Holder>()

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val addressObj = item.optJSONObject("address")

            val wallet = addressObj?.optString("hash", "") ?: ""

            val balance = rawToDecimal(
                item.optString("value", "0"),
                decimals
            )

            val isContract =
                addressObj?.optBoolean("is_contract", false) ?: false

            val label = addressObj?.optString("name", "") ?: ""

            if (wallet.isNotBlank()) {
                holders.add(
                    Holder(wallet, balance, isContract, label)
                )
            }
        }

        return TokenSnapshot(
            chain,
            address,
            info.optString("name", "Unknown"),
            info.optString("symbol", "TOKEN"),
            decimals,
            holderCount,
            supply,
            holders,
            "Blockscout"
        )
    }

    private fun rawToDecimal(raw: String, decimals: Int): BigDecimal =
        try {
            BigDecimal(raw).movePointLeft(decimals)
        } catch (_: Exception) {
            BigDecimal.ZERO
        }
}

object HttpJson {

    fun get(url: String): org.json.JSONObject {
        val connection =
            java.net.URL(url).openConnection() as java.net.HttpURLConnection

        connection.requestMethod = "GET"
        connection.connectTimeout = 18000
        connection.readTimeout = 25000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty(
            "User-Agent",
            "HolderAccumulationScanner/0.1"
        )

        try {
            val code = connection.responseCode

            val stream =
                if (code in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

            val body = stream.bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }

            if (code !in 200..299) {
                error("HTTP $code: ${body.take(300)}")
            }

            return org.json.JSONObject(body)

        } finally {
            connection.disconnect()
        }
    }
}

class HistoryDb(context: android.content.Context) :
    android.database.sqlite.SQLiteOpenHelper(
        context,
        "holder_history.db",
        null,
        1
    ) {

    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {

        db.execSQL(
            "CREATE TABLE scans(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "chain TEXT NOT NULL, " +
                "address TEXT NOT NULL, " +
                "name TEXT, " +
                "symbol TEXT, " +
                "holder_count INTEGER, " +
                "total_supply TEXT, " +
                "decimals INTEGER, " +
                "source TEXT, " +
                "ts INTEGER)"
        )

        db.execSQL(
            "CREATE TABLE balances(" +
                "scan_id INTEGER NOT NULL, " +
                "wallet TEXT NOT NULL, " +
                "balance TEXT NOT NULL, " +
                "is_contract INTEGER NOT NULL, " +
                "label TEXT, " +
                "PRIMARY KEY(scan_id,wallet))"
        )

        db.execSQL(
            "CREATE INDEX idx_scans_token_ts ON scans(chain,address,ts)"
        )
    }

    override fun onUpgrade(
        db: android.database.sqlite.SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int
    ) {
    }

    fun latest(chain: String, address: String): StoredSnapshot? {

        val db = readableDatabase

        db.rawQuery(
            "SELECT id,holder_count,ts FROM scans " +
                "WHERE chain=? AND address=? ORDER BY ts DESC LIMIT 1",
            arrayOf(chain, address.lowercase())
        ).use { c ->

            if (!c.moveToFirst()) return null

            val id = c.getLong(0)
            val balances = linkedMapOf<String, BigDecimal>()

            db.rawQuery(
                "SELECT wallet,balance FROM balances WHERE scan_id=?",
                arrayOf(id.toString())
            ).use { b ->

                while (b.moveToNext()) {
                    balances[b.getString(0)] =
                        BigDecimal(b.getString(1))
                }
            }

            return StoredSnapshot(
                c.getLong(1),
                c.getLong(2),
                balances
            )
        }
    }

    fun save(token: TokenSnapshot) {

        val db = writableDatabase
        db.beginTransaction()

        try {
            val values = android.content.ContentValues().apply {
                put("chain", token.chain)
                put("address", token.address.lowercase())
                put("name", token.name)
                put("symbol", token.symbol)
                put("holder_count", token.holderCount)
                put("total_supply", token.totalSupply.toPlainString())
                put("decimals", token.decimals)
                put("source", token.source)
                put("ts", token.timestamp)
            }

            val id = db.insertOrThrow("scans", null, values)

            token.holders.forEach { h ->

                val row = android.content.ContentValues().apply {
                    put("scan_id", id)
                    put("wallet", h.address.lowercase())
                    put("balance", h.balance.toPlainString())
                    put("is_contract", if (h.isContract) 1 else 0)
                    put("label", h.label)
                }

                db.insert("balances", null, row)
            }

            db.setTransactionSuccessful()

        } finally {
            db.endTransaction()
        }
    }
}

data class StoredSnapshot(
    val holderCount: Long,
    val timestamp: Long,
    val balances: Map<String, BigDecimal>
)

object AccumulationAnalyzer {

    fun createReport(
        token: TokenSnapshot,
        previous: StoredSnapshot?
    ): String {

        val out = StringBuilder()

        out.append("گزارش تحلیل هولدرها\n━━━━━━━━━━━━━━━━━━━━\n")

        out.append(
            "نام: ${token.name} (${token.symbol})\n" +
                "شبکه: ${token.chain}\n" +
                "قرارداد: ${token.address}\n"
        )

        out.append(
            "تعداد هولدر ثبت‌شده: ${formatLong(token.holderCount)}\n"
        )

        out.append("آدرس‌های بزرگ دریافت‌شده: ${token.holders.size}\n")

        out.append(
            "عرضه کل: ${formatDecimal(token.totalSupply)} ${token.symbol}\n" +
                "منبع: ${token.source}\n"
        )

        out.append(
            "زمان اسکن: ${
                java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm",
                    java.util.Locale.US
                ).format(java.util.Date(token.timestamp))
            }\n"
        )

        val top10 = token.holders.take(10).fold(BigDecimal.ZERO) { a, h ->
            a.add(h.balance)
        }

        val top20 = token.holders.take(20).fold(BigDecimal.ZERO) { a, h ->
            a.add(h.balance)
        }

        if (token.totalSupply > BigDecimal.ZERO) {
            out.append(
                "سهم ۱۰ آدرس اول از عرضه کل: ${
                    percent(top10, token.totalSupply)
                }\n"
            )

            out.append(
                "سهم ۲۰ آدرس اول از عرضه کل: ${
                    percent(top20, token.totalSupply)
                }\n"
            )
        }

        if (previous == null) {

            out.append("\nنتیجه انباشت: هنوز قابل تعیین نیست\n")

            out.append(
                "این اولین اسکن ذخیره‌شده است؛ برای تشخیص روند، " +
                    "اسکن‌های بعدی را در روزهای آینده انجام دهید.\n"
            )

            out.append(
                "امتیاز انباشت: محاسبه نمی‌شود؛ " +
                    "امتیاز اولیه ساختگی نمایش داده نمی‌شود.\n"
            )

        } else {

            val hours = (
                (token.timestamp - previous.timestamp) / 3600000L
            ).coerceAtLeast(0)

            val holderDelta =
                token.holderCount - previous.holderCount

            val holderPct =
                if (previous.holderCount > 0) {
                    holderDelta.toDouble() * 100.0 /
                        previous.holderCount
                } else {
                    0.0
                }

            val current = token.holders.associate {
                it.address.lowercase() to it.balance
            }

            val common = previous.balances.keys.intersect(current.keys)

            var oldSum = BigDecimal.ZERO
            var newSum = BigDecimal.ZERO
            var increased = 0
            var decreased = 0

            common.forEach { wallet ->

                val old = previous.balances[wallet] ?: BigDecimal.ZERO
                val now = current[wallet] ?: BigDecimal.ZERO

                oldSum = oldSum.add(old)
                newSum = newSum.add(now)

                if (now > old) increased++
                if (now < old) decreased++
            }

            val netPct =
                if (oldSum > BigDecimal.ZERO) {
                    newSum.subtract(oldSum)
                        .multiply(BigDecimal("100"))
                        .divide(oldSum, 4, RoundingMode.HALF_UP)
                        .toDouble()
                } else {
                    0.0
                }

            out.append(
                "\nمقایسه با اسکن قبلی (حدود $hours ساعت قبل):\n"
            )

            out.append(
                "تغییر تعداد هولدرها: ${signed(holderDelta)} " +
                    "(${String.format(java.util.Locale.US, "%.2f", holderPct)}%)\n"
            )

            out.append("آدرس‌های مشترک قابل مقایسه: ${common.size}\n")
            out.append("افزایش موجودی: $increased | کاهش موجودی: $decreased\n")

            out.append(
                "تغییر خالص موجودی آدرس‌های مشترک: " +
                    "${String.format(java.util.Locale.US, "%.2f", netPct)}%\n"
            )

            if (common.size < 5) {

                out.append(
                    "\nنتیجه انباشت: داده مشترک کافی نیست؛ " +
                        "حداقل ۵ آدرس مشترک لازم است.\n"
                )

            } else {

                var score = 50

                if (holderPct >= 1.0) score += 10
                else if (holderPct <= -1.0) score -= 10

                if (netPct >= 2.0) score += 20
                else if (netPct <= -2.0) score -= 20

                if (increased > decreased) score += 10
                else if (decreased > increased) score -= 10

                score = score.coerceIn(0, 100)

                out.append(
                    "\nامتیاز تغییرات بین دو اسکن: $score از ۱۰۰\nتفسیر: "
                )

                out.append(
                    when {
                        score >= 65 ->
                            "شواهد اولیه به نفع انباشت در آدرس‌های بزرگ است."

                        score <= 35 ->
                            "شواهد اولیه به نفع توزیع یا کاهش موجودی آدرس‌های بزرگ است."

                        else ->
                            "داده‌ها خنثی یا متناقض‌اند؛ انباشت قطعی دیده نمی‌شود."
                    }
                )

                out.append(
                    "\nاطمینان: پایین تا متوسط؛ مقایسه فقط بین دو اسکن " +
                        "و حداکثر ۱۰۰ آدرس بزرگ است.\n"
                )
            }
        }

        out.append("\n۱۰ آدرس بزرگ فعلی:\n")

        token.holders.take(10).forEachIndexed { i, h ->

            out.append(
                "${i + 1}. ${h.address.take(10)}…${h.address.takeLast(6)} " +
                    "| ${formatDecimal(h.balance)} ${token.symbol}"
            )

            if (h.isContract) out.append(" | قرارداد")
            if (h.label.isNotBlank()) out.append(" | ${h.label}")

            out.append("\n")
        }

        out.append("\nمحدودیت‌ها:\n")
        out.append(
            "• انتقال بین کیف پول‌های یک مالک ممکن است شبیه خرید یا فروش دیده شود.\n"
        )
        out.append(
            "• برچسب‌گذاری کامل صرافی‌ها، بریج‌ها و خزانه‌ها هنوز اضافه نشده است.\n"
        )
        out.append(
            "• داده تاریخی قبل از اولین اسکن روی گوشی موجود نیست.\n"
        )
        out.append(
            "• این گزارش تحلیل داده آنچین است، نه توصیه خرید یا فروش."
        )

        return out.toString()
    }

    private fun formatLong(v: Long) =
        String.format(java.util.Locale.US, "%,d", v)

    private fun signed(v: Long) =
        if (v > 0) "+$v" else v.toString()

    private fun formatDecimal(v: BigDecimal) =
        v.setScale(4, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()

    private fun percent(part: BigDecimal, whole: BigDecimal) =
        part.multiply(BigDecimal("100"))
            .divide(whole, 4, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString() + "%"
}
