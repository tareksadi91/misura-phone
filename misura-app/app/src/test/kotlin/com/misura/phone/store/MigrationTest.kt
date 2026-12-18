package com.misura.phone.store

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A database as v4 (exported schema) left it opens as v5: the widgets table appears and what was kept stays (Room checks the result). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MigrationTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val name = "migrate-${System.nanoTime()}.db"
    @After fun clean() { ctx.deleteDatabase(name) }

    @Test fun fourToFiveAddsWidgetsAndKeepsTripFacts() {
        val schema = Json.parseToJsonElement(File("schemas/com.misura.phone.store.MisuraDb/4.json").readText()).jsonObject["database"]!!.jsonObject
        SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use { db ->
            schema["entities"]!!.jsonArray.forEach { e -> val o = e.jsonObject
                db.execSQL(o["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", o["tableName"]!!.jsonPrimitive.content)) }
            schema["setupQueries"]!!.jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL("INSERT INTO trip_facts (`key`, endsAt, json) VALUES ('1:2', 3, 'sealed')")
            db.version = 4
        }
        val db = MisuraDb.open(ctx, name)
        try {
            runBlocking {
                assertEquals("sealed", db.dao().tripFact("1:2")!!.json)
                db.dao().upsertWidget(WidgetRow("habit1", "sealed"))
                assertEquals(listOf("habit1"), db.dao().widgets().map { it.id })
            }
        } finally { db.close() }
    }
}
