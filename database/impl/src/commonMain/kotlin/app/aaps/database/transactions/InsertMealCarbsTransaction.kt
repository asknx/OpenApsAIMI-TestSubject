package app.aaps.database.transactions

import app.aaps.database.entities.Carbs
import app.aaps.database.entities.UserEntry

/** A meal and its audit entries must commit or roll back together. */
class InsertMealCarbsTransaction(
    private val rows: List<Carbs>,
    private val entries: List<UserEntry>
) : Transaction<Unit>() {

    override suspend fun run() {
        require(rows.size in 1..2 && rows.all { it.id == 0L && it.amount.isFinite() && it.amount > 0 })
        rows.forEach { database.carbsDao.insertNewEntry(it) }
        entries.forEach { database.userEntryDao.insert(it) }
    }
}
