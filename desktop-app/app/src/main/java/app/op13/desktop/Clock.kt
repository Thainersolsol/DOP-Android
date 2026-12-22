package app.op13.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.text.format.DateFormat as Fmt
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.temporal.IsoFields
import java.time.temporal.WeekFields
import java.util.Date
import java.util.Locale

/** Date and time as chosen in DOP Settings. */
object Clock {
    val DATES = listOf("" to "Same as the phone", "EEE d MMM" to "", "d MMM yyyy" to "", "dd/MM/yyyy" to "", "dd.MM.yyyy" to "", "MM/dd/yyyy" to "", "yyyy-MM-dd" to "").map { (p, n) -> p to n.ifEmpty { SimpleDateFormat(p, Locale.getDefault()).format(Date()) } }
    fun time(c: Context, p: Prefs, now: Date = Date()): String {
        val h24 = when (p.timeStyle) { "24" -> true; "12" -> false; else -> Fmt.is24HourFormat(c) }
        return SimpleDateFormat((if (h24) "HH:mm" else "h:mm") + (if (p.seconds) ":ss" else "") + if (h24) "" else " a", Locale.getDefault()).format(now)
    }
    fun date(p: Prefs, now: Date = Date()): String = if (p.dateStyle.isEmpty()) java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(now) else SimpleDateFormat(p.dateStyle, Locale.getDefault()).format(now)
    fun week(d: LocalDate) = d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    fun bar(c: Context, p: Prefs): String { val n = Date(); return time(c, p, n) + if (p.showDate) "\n" + date(p, n) + (if (p.weekInBar) "  W${week(LocalDate.now())}" else "") else "" }
}

/** One month, with optional week numbers. A click on a day opens it in the calendar app. */
@SuppressLint("ViewConstructor")
class MonthView(private val ui: Ui, private val p: Prefs, private val open: (LocalDate) -> Unit) : LinearLayout(ui.c) {
    private var month = YearMonth.now()
    init { orientation = VERTICAL; build() }

    private fun build() {
        removeAllViews()
        val head = ui.row(); val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()).replaceFirstChar(Char::uppercase)
        head.addView(ui.label("$name ${month.year}", 14f, bold = true).apply { setPadding(ui.dp(8), 0, 0, 0); isClickable = true; tooltipText = "Go to today"; setOnClickListener { month = YearMonth.now(); build() } }, ui.lp(0, Ui.WRAP, 1f))
        fun arrow(turn: Float, n: String, by: Long) = head.addView(FrameLayout(context).apply { addView(ui.icon(R.drawable.ic_back).apply { rotation = turn }, FrameLayout.LayoutParams(ui.dp(16), ui.dp(16), Gravity.CENTER)); contentDescription = n; ui.clickable(this, 5); setOnClickListener { month = month.plusMonths(by); build() } }, ui.lp(34, 32))
        arrow(0f, "Previous month", -1); arrow(180f, "Next month", 1)
        addView(head, ui.lp(Ui.MATCH, 36, b = 4))
        val first = if (p.firstDay in 1..7) DayOfWeek.of(p.firstDay) else WeekFields.of(Locale.getDefault()).firstDayOfWeek
        val row = ui.row(); if (p.weeks) row.addView(cell("W", ui.sub, 11f), ui.lp(34, 26))
        for (i in 0..6) row.addView(cell(first.plus(i.toLong()).getDisplayName(TextStyle.NARROW_STANDALONE, Locale.getDefault()), ui.sub, 12f), ui.lp(0, 26, 1f)); addView(row)
        var d = month.atDay(1); while (d.dayOfWeek != first) d = d.minusDays(1)
        val today = LocalDate.now()
        repeat(6) {
            val r = ui.row(); val start = d
            if (p.weeks) r.addView(cell("${Clock.week((0..6).map { start.plusDays(it.toLong()) }.first { it.dayOfWeek == DayOfWeek.THURSDAY })}", ui.accent, 11f), ui.lp(34, 36))
            repeat(7) {
                val day = d; val now = day == today; val inside = YearMonth.from(day) == month
                val f = FrameLayout(context); f.addView(cell("${day.dayOfMonth}", if (now) ui.onAccent else if (inside) ui.text else (ui.sub and 0xFFFFFF) or (0x70 shl 24), 13f).apply { ui.clickable(this, 16, if (now) ui.accent else 0); contentDescription = day.toString(); setOnClickListener { open(day) } }, FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.CENTER))
                r.addView(f, ui.lp(0, 36, 1f)); d = d.plusDays(1)
            }
            addView(r)
        }
    }
    private fun cell(s: String, c: Int, size: Float) = ui.label(s, size, c).apply { gravity = Gravity.CENTER }
}
