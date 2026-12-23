package app.familychat.android.data

import net.zetetic.database.sqlcipher.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Everything the app remembers, in one SQLCipher-encrypted Room database. The passphrase comes
 * from [DbKey]; nothing in the file (or its write-ahead log) is readable without it.
 *
 * Schema version 4 (1 → 2 added the attachment columns of `messages`, 2 → 3 groups, 3 → 4 when each member joined).
 * Phones in use hold real chats:
 * every change of the schema needs a migration here and a test that keeps the old rows.
 */
@Database(
    entities = [
        AccountEntity::class,
        ContactEntity::class,
        MessageEntity::class,
        ScheduledEntity::class,
        ReceiptEntity::class,
        GroupEntity::class,
        JoinRequestEntity::class,
        GroupMemberEntity::class,
        DeliveryEntity::class,
        DraftEntity::class,
        ChatPrefsEntity::class,
        ChatListEntity::class,
        ChatListMemberEntity::class,
        BlockedEntity::class,
        StoryEntity::class,
        StoryMutedEntity::class,
        SessionEntity::class,
        PreKeyEntity::class,
        SignedPreKeyEntity::class,
        KyberPreKeyEntity::class,
        KyberBaseKeyEntity::class,
        IdentityEntity::class,
        SenderKeyEntity::class,
    ],
    version = AppDb.VERSION,
    exportSchema = true,
)
abstract class AppDb : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun contactDao(): ContactDao
    abstract fun messageDao(): MessageDao
    abstract fun groupDao(): GroupDao
    abstract fun signalDao(): SignalDao
    abstract fun chatListDao(): ChatListDao
    abstract fun storyDao(): StoryDao

    companion object {
        const val DEFAULT_NAME = "familychat.db"
        /** The shape of the data this app version reads and writes. */
        const val VERSION = 16

        /** Messages can carry a file. Only adds nullable columns, so every existing row stays as it is. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for ((column, type) in listOf(
                    "attKind" to "TEXT", "attMime" to "TEXT", "attFileName" to "TEXT", "attSize" to "INTEGER", "attWidth" to "INTEGER",
                    "attHeight" to "INTEGER", "attDurationMs" to "INTEGER", "attPreview" to "TEXT", "attMediaId" to "TEXT", "attKey" to "TEXT",
                    "attDigest" to "TEXT", "attLocalPath" to "TEXT", "attTransfer" to "TEXT", "attFailure" to "TEXT",
                )) db.execSQL("ALTER TABLE messages ADD COLUMN $column $type")
            }
        }

        /** Groups: three new tables and the sender of a group message. Existing rows stay as they are. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN sender TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chat_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `photo` TEXT, " +
                        "`revision` INTEGER NOT NULL, `lastEditor` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `group_members` (`groupId` TEXT NOT NULL, `userId` TEXT NOT NULL, `admin` INTEGER NOT NULL, " +
                        "`position` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `userId`))",
                )
                db.execSQL("CREATE TABLE IF NOT EXISTS `deliveries` (`messageId` TEXT NOT NULL, `userId` TEXT NOT NULL, `status` TEXT NOT NULL, PRIMARY KEY(`messageId`, `userId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_deliveries_userId_status` ON `deliveries` (`userId`, `status`)")
            }
        }

        /** When each member joined a group, and when this phone's own membership began: so that a leave counts for the right one. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_groups ADD COLUMN selfSince INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE group_members ADD COLUMN since INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Replies, forwards, edits, deletions for everyone, stars and reactions. Existing rows stay as they are. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN replyTo TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN forwarded INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN editedAt INTEGER")
                db.execSQL("ALTER TABLE messages ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN starred INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN reactions TEXT")
            }
        }

        /** Drafts, and when a message was delivered and read (for "message info"). Existing rows stay as they are. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN deliveredAt INTEGER")
                db.execSQL("ALTER TABLE messages ADD COLUMN readAt INTEGER")
                db.execSQL("ALTER TABLE deliveries ADD COLUMN deliveredAt INTEGER")
                db.execSQL("ALTER TABLE deliveries ADD COLUMN readAt INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS `drafts` (`peerUserId` TEXT NOT NULL, `text` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`peerUserId`))")
            }
        }

        /** 6 → 7: messages that are to be sent at a later time. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `scheduled` (`id` TEXT NOT NULL, `peerUserId` TEXT NOT NULL, `body` TEXT NOT NULL, `sendAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `failed` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_scheduled_sendAt` ON `scheduled` (`sendAt`)")
            }
        }

        /** 7 → 8: the small preview of a web address in a message. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE messages ADD COLUMN preview TEXT")
        }

        /** 8 → 9: messages pinned to the top of a chat. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN pinnedUntil INTEGER")
                db.execSQL("ALTER TABLE messages ADD COLUMN pinnedAt INTEGER")
            }
        }

        /** 9 → 10: what is set for a chat (archived, pinned, muted, marked unread), the owner's lists, and blocked people. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_prefs` (`chatId` TEXT NOT NULL, `archived` INTEGER NOT NULL, `pinnedAt` INTEGER, `mutedUntil` INTEGER, `markedUnread` INTEGER NOT NULL, PRIMARY KEY(`chatId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_list_members` (`listId` TEXT NOT NULL, `chatId` TEXT NOT NULL, PRIMARY KEY(`listId`, `chatId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_list_members_chatId` ON `chat_list_members` (`chatId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `blocked` (`userId` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`userId`))")
            }
        }

        /** Places, contacts, polls and events in a message, and what people answered. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `share` TEXT")
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `answers` TEXT")
            }
        }

        /** Round video notes. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `attRound` INTEGER")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `attWaveform` TEXT")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `mentions` TEXT")
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `deletedBy` TEXT")
                db.execSQL("ALTER TABLE `chat_groups` ADD COLUMN `settings` TEXT")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `sharedBy` TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS `join_requests` (`groupId` TEXT NOT NULL, `userId` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `userId`))")
            }
        }

        /** Statuses: what is shown for a day, and whose are not wanted among the others. Only adds tables. */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `stories` (`id` TEXT NOT NULL, `authorId` TEXT NOT NULL, `mine` INTEGER NOT NULL, `text` TEXT NOT NULL, `background` INTEGER NOT NULL, `postedAt` INTEGER NOT NULL, `seenAt` INTEGER, `liked` INTEGER NOT NULL, `state` TEXT NOT NULL, `failure` TEXT, `audience` TEXT, `views` TEXT, `attKind` TEXT, `attMime` TEXT, `attSize` INTEGER, `attWidth` INTEGER, `attHeight` INTEGER, `attDurationMs` INTEGER, `attPreview` TEXT, `attMediaId` TEXT, `attKey` TEXT, `attDigest` TEXT, `attLocalPath` TEXT, `attTransfer` TEXT, `attFailure` TEXT, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stories_authorId` ON `stories` (`authorId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `story_muted` (`userId` TEXT NOT NULL, PRIMARY KEY(`userId`))")
            }
        }

        /**
         * Opens (creating if necessary) the encrypted database [name] in the app's database
         * directory. Keep one instance per process and file. The file itself is opened lazily on
         * first use, so a wrong [key] shows up as an exception from the first query.
         *
         * [key] is not modified and may be discarded by the caller afterwards.
         */
        fun open(context: Context, name: String = DEFAULT_NAME, key: ByteArray = DbKey.getOrCreate(context)): AppDb {
            System.loadLibrary("sqlcipher")
            // clearPassphrase = false: the helper must be able to reopen the file (Room closes and
            // reopens connections); it works on its own copy so the caller's array stays intact.
            val factory = SupportOpenHelperFactory(key.copyOf(), null, false)
            return Room.databaseBuilder(context.applicationContext, AppDb::class.java, name)
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
                .build()
        }

        /**
         * The [VERSION] of the data in the file [name] as it lies on the phone; null if there is none yet, or it
         * could not be told (then [open] decides, as it always did). Only looks: nothing in the file changes, and a
         * file that cannot be read is left exactly where it is.
         */
        fun storedVersion(context: Context, name: String = DEFAULT_NAME, key: ByteArray = DbKey.getOrCreate(context)): Int? {
            val file = context.getDatabasePath(name)
            if (!file.isFile) return null
            return try {
                System.loadLibrary("sqlcipher")
                // its own "do nothing" for a file it cannot read: the library's usual answer to that is deleting the file
                val db = SQLiteDatabase.openDatabase(file.path, key.copyOf(), null, SQLiteDatabase.OPEN_READONLY, { _, _ -> }, null)
                try { db.version } finally { db.close() }
            } catch (e: Exception) {
                null
            }
        }

        /**
         * [open] — or null where the phone holds data written by a NEWER version of the app (an older one was put
         * over it). This version cannot read that, and Room would end the app over it at every start; the data
         * stays untouched until a version that can read it is installed again.
         */
        fun openIfReadable(context: Context, name: String = DEFAULT_NAME, key: ByteArray = DbKey.getOrCreate(context)): AppDb? =
            if ((storedVersion(context, name, key) ?: 0) > VERSION) null else open(context, name, key)
    }
}
