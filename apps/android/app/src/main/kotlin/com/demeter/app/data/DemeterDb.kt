package com.demeter.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AccountEntity::class,
        WindowEvidenceEntity::class,
        ReminderRuleEntity::class,
        ScheduledReminderEntity::class,
        ReminderEventEntity::class,
        InboxLedgerEntity::class,
        PendingImportEntity::class,
        ImportRecordEntity::class,
        BridgePairingEntity::class,
        BridgeWindowLinkEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class DemeterDb : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun evidenceDao(): EvidenceDao
    abstract fun reminderDao(): ReminderDao
    abstract fun inboxDao(): InboxDao
    abstract fun bridgeDao(): BridgeDao
    abstract fun recentImportsDao(): RecentImportsDao

    companion object {
        /**
         * v2 adds the automatic-capture tables. Additive only: existing evidence, rules and
         * schedules are untouched. SQL mirrors Room's generated schema exactly, which Room
         * validates on first open after the upgrade.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `inbox_ledger` (`source` TEXT NOT NULL, `documentId` TEXT NOT NULL, " +
                        "`lastModifiedEpochMs` INTEGER NOT NULL, `processedAtEpochSec` INTEGER NOT NULL, " +
                        "`outcome` TEXT NOT NULL, `importId` TEXT, PRIMARY KEY(`source`, `documentId`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_imports` (`id` TEXT NOT NULL, `createdAtEpochSec` INTEGER NOT NULL, " +
                        "`source` TEXT NOT NULL, `provider` TEXT, `capturedAtEpochSec` INTEGER NOT NULL, " +
                        "`windowsJson` TEXT NOT NULL, `reason` TEXT NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `import_records` (`importId` TEXT NOT NULL, `createdAtEpochSec` INTEGER NOT NULL, " +
                        "`source` TEXT NOT NULL, `accountId` TEXT NOT NULL, `evidenceRowIdsCsv` TEXT NOT NULL, " +
                        "`summary` TEXT NOT NULL, `undone` INTEGER NOT NULL, PRIMARY KEY(`importId`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bridge_pairings` (`bridgeId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`publicKeyB64` TEXT NOT NULL, `keyId` TEXT NOT NULL, `pairedAtEpochSec` INTEGER NOT NULL, " +
                        "`lastSeq` INTEGER NOT NULL, `lastIssuedAtEpochSec` INTEGER, `lastCheckedAtEpochSec` INTEGER, " +
                        "`lastStatus` TEXT, PRIMARY KEY(`bridgeId`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bridge_window_links` (`windowKey` TEXT NOT NULL, `bridgeId` TEXT NOT NULL, " +
                        "`accountId` TEXT NOT NULL, `windowId` TEXT NOT NULL, `label` TEXT NOT NULL, " +
                        "`linkedAtEpochSec` INTEGER NOT NULL, PRIMARY KEY(`windowKey`))",
                )
            }
        }

        /**
         * v3 records whether the screen showed the reset's time. Additive: every earlier row
         * becomes "time shown" (1), which is what Demeter assumed when it was written. SQL
         * mirrors Room's generated column, default included.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `window_evidence` ADD COLUMN `resetTimeShown` INTEGER NOT NULL DEFAULT 1")
            }
        }

        fun build(context: Context): DemeterDb =
            Room.databaseBuilder(context, DemeterDb::class.java, "demeter.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
