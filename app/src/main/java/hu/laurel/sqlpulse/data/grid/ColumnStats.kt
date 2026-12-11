package hu.laurel.sqlpulse.data.grid

import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ResultTable
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Statistics for a single column computed over loaded rows.
 * Numeric stats (sum, avg, min, max) are only computed when values parse as numbers.
 */
data class ColumnStats(
    val rowCount: Int,
    val nullCount: Int,
    val distinctCount: Int,
    val sum: BigDecimal?,
    val average: String?,
    val min: String?,
    val max: String?,
    /** Median, quartiles and outliers; [OutlierOutcome.NotApplicable] for non-numeric columns. */
    val distribution: OutlierOutcome = OutlierOutcome.NotApplicable,
) {
    val nonNullCount: Int get() = rowCount - nullCount
}

object ColumnStatsComputer {
    /**
     * Computes statistics for a column at the given index in a result table.
     * Works on the loaded rows (no re-query). Numeric stats require all non-null
     * values to parse as BigDecimal; min/max text/date use lexicographic comparison.
     */
    fun compute(table: ResultTable, columnIndex: Int): ColumnStats? {
        if (columnIndex !in table.columns.indices || table.rows.isEmpty()) {
            return null
        }

        var nullCount = 0
        var sum: BigDecimal? = BigDecimal.ZERO
        var allNumeric = true
        var minText: String? = null
        var maxText: String? = null

        val seen = mutableSetOf<String>()

        // Every non-null value counts towards the distinct count and the text min/max; the two
        // ends are only ever set together.
        fun note(text: String) {
            seen.add(text)
            val min = minText
            val max = maxText
            if (min == null || max == null) {
                minText = text
                maxText = text
            } else {
                if (text < min) minText = text
                if (text > max) maxText = text
            }
        }

        for (value in table.rows.mapNotNull { it.getOrNull(columnIndex) }) {
            when (value) {
                is CellValue.Null -> nullCount++
                is CellValue.Number -> {
                    val decimal = value.value.toBigDecimalOrNull()
                    if (decimal != null && sum != null) {
                        sum += decimal
                    } else {
                        sum = null
                        allNumeric = false
                    }
                    note(value.value)
                }
                is CellValue.Bool -> {
                    val num = if (value.value) BigDecimal.ONE else BigDecimal.ZERO
                    sum = sum?.plus(num)
                    note(if (value.value) "1" else "0")
                }
                is CellValue.Date -> {
                    note(value.value)
                    allNumeric = false
                }
                is CellValue.Text -> {
                    note(value.value)
                    allNumeric = false
                }
                is CellValue.Blob -> {
                    note(value.sizeBytes.toString())
                }
            }
        }

        // Distinct count includes only non-null values; NULL is not counted
        val distinctCount = seen.size

        val avgStr = if (allNumeric && sum != null && (table.rowCount - nullCount) > 0) {
            val avg = sum.divide(
                BigDecimal(table.rowCount - nullCount),
                6,
                RoundingMode.HALF_UP,
            )
            // Strip trailing zeros after decimal point
            avg.stripTrailingZeros().toPlainString()
        } else {
            null
        }

        return ColumnStats(
            rowCount = table.rowCount,
            nullCount = nullCount,
            distinctCount = distinctCount,
            sum = if (allNumeric && sum != null && sum != BigDecimal.ZERO) sum else null,
            average = avgStr,
            min = minText,
            max = maxText,
            distribution = Outliers.analyzeColumn(table, columnIndex),
        )
    }
}
