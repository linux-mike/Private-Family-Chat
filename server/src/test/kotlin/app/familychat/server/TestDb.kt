package app.familychat.server

import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.PublicPreKey
import app.familychat.protocol.SignedPublicPreKey
import app.familychat.protocol.b64
import org.testcontainers.containers.PostgreSQLContainer
import kotlin.random.Random

/** One Postgres container for the whole test JVM; each test gets an empty, migrated schema. */
object TestDb {
    private val pg = PostgreSQLContainer("postgres:17-alpine").apply { start() }

    /** Every call gets its own empty media folder. */
    fun config(maxMediaBytes: Long = 5_000_000, mediaQuotaBytes: Long = 50_000_000, mediaReserveBytes: Long = 0) = Config(
        dbUrl = pg.jdbcUrl, dbUser = pg.username, dbPassword = pg.password,
        mediaDir = java.nio.file.Files.createTempDirectory("fc-media").toFile().apply { deleteOnExit() }.path,
        maxMediaBytes = maxMediaBytes, mediaQuotaBytes = mediaQuotaBytes, mediaReserveBytes = mediaReserveBytes,
    )

    fun fresh(migrate: Boolean = true): Db {
        val db = Db(config())
        db.tx { c -> c.createStatement().use { it.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;") } }
        if (migrate) Migrations.run(db)
        return db
    }
}

fun rnd(n: Int): String = Random.nextBytes(n).b64()

fun fakeKeys(oneTime: Int = 3): DeviceKeys = DeviceKeys(
    registrationId = Random.nextInt(1, 16380),
    identityKey = rnd(33),
    signedPreKey = SignedPublicPreKey(1, rnd(33), rnd(64)),
    lastResortKyberPreKey = SignedPublicPreKey(1, rnd(1569), rnd(64)),
    oneTimePreKeys = (1..oneTime).map { PublicPreKey(it, rnd(33)) },
    oneTimeKyberPreKeys = (2..oneTime + 1).map { SignedPublicPreKey(it, rnd(1569), rnd(64)) },
)
