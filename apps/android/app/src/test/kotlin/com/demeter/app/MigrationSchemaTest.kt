package com.demeter.app

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.demeter.app.data.DemeterDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * The owner's phone runs v1.8.0 (database version 1). Room checks every table against its
 * generated schema on the first open after the upgrade and crashes on any difference, so the
 * v1 schema plus every migration must equal what Room generates today, statement for statement.
 */
class MigrationSchemaTest {

    /** The schema v1.8.0 shipped (Room version 1), as its generated code created it. */
    private val v1Schema = listOf(
        "CREATE TABLE IF NOT EXISTS `accounts` (`id` TEXT NOT NULL, `provider` TEXT NOT NULL, `nickname` TEXT NOT NULL, `createdAtEpochSec` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `window_evidence` (`rowId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `windowId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `label` TEXT NOT NULL, `kind` TEXT NOT NULL, `capacityType` TEXT NOT NULL, `remainingPercent` INTEGER, `resetAtEpochSec` INTEGER, `durationMinutes` INTEGER, `observedAtEpochSec` INTEGER NOT NULL, `source` TEXT NOT NULL, `confirmation` TEXT NOT NULL, `note` TEXT, `deleted` INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS `index_window_evidence_windowId` ON `window_evidence` (`windowId`)",
        "CREATE INDEX IF NOT EXISTS `index_window_evidence_accountId` ON `window_evidence` (`accountId`)",
        "CREATE TABLE IF NOT EXISTS `reminder_rules` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `windowId` TEXT NOT NULL, `leadMinutesCsv` TEXT NOT NULL, `evidencePolicy` TEXT NOT NULL, `remindWhenUnknown` INTEGER NOT NULL, `minRemainingPercent` INTEGER NOT NULL, `quietStartMinuteOfDay` INTEGER, `quietEndMinuteOfDay` INTEGER, `enabled` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_reminder_rules_windowId` ON `reminder_rules` (`windowId`)",
        "CREATE TABLE IF NOT EXISTS `scheduled_reminders` (`requestCode` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `logicalId` TEXT NOT NULL, `ruleId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `windowId` TEXT NOT NULL, `leadMinutes` INTEGER NOT NULL, `triggerAtEpochSec` INTEGER NOT NULL, `resetAtEpochSec` INTEGER NOT NULL, `shiftedFromEpochSec` INTEGER, `state` TEXT NOT NULL, `reason` TEXT, `deliveredAtEpochSec` INTEGER)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_scheduled_reminders_logicalId` ON `scheduled_reminders` (`logicalId`)",
        "CREATE TABLE IF NOT EXISTS `reminder_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `atEpochSec` INTEGER NOT NULL, `accountId` TEXT, `windowId` TEXT, `type` TEXT NOT NULL, `message` TEXT NOT NULL)",
        "CREATE INDEX IF NOT EXISTS `index_reminder_events_accountId` ON `reminder_events` (`accountId`)",
    )

    private fun sqlOf(migration: Migration): List<String> {
        val statements = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            check(method.name == "execSQL") { "migration used ${method.name}, which this test does not model" }
            statements += args!![0] as String
            null
        } as SupportSQLiteDatabase
        migration.migrate(db)
        return statements
    }

    /** Room's generated CREATE statements for the current version, read from the KSP output. */
    private fun generatedSchema(): List<String> {
        val file = listOf("debug", "release")
            .map { File("build/generated/ksp/$it/java/com/demeter/app/data/DemeterDb_Impl.java") }
            .firstOrNull { it.exists() }
        assertTrue("Room's generated DemeterDb_Impl.java was not found under build/generated/ksp", file != null)
        return Regex("""execSQL\("(CREATE (?:UNIQUE )?(?:TABLE|INDEX) IF NOT EXISTS `[^"]*)"\)""")
            .findAll(file!!.readText())
            .map { it.groupValues[1] }
            .toList()
    }

    @Test
    fun `a v1 database migrated to the current version has exactly Room's schema`() {
        var schema = v1Schema
        for (migration in listOf(DemeterDb.MIGRATION_1_2, DemeterDb.MIGRATION_2_3)) {
            for (sql in sqlOf(migration)) {
                val addColumn = Regex("""ALTER TABLE `(\w+)` ADD COLUMN (.+)""").matchEntire(sql)
                schema = if (addColumn == null) {
                    schema + sql
                } else {
                    val (table, column) = addColumn.destructured
                    val create = "CREATE TABLE IF NOT EXISTS `$table` ("
                    schema.map { if (it.startsWith(create)) it.removeSuffix(")") + ", $column)" else it }
                }
            }
        }
        assertEquals(generatedSchema().sorted(), schema.sorted())
    }
}
