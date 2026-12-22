package app.familychat.server

import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.PublicPreKey
import app.familychat.protocol.SignedPublicPreKey
import app.familychat.protocol.b64
import org.testcontainers.containers.PostgreSQLContainer
import kotlin.random.Random

/** Where the tests' Postgres is reached. */
class TestPg(val jdbcUrl: String, val username: String, val password: String) {
    companion object {
        /**
         * One Postgres for the whole test JVM: a container, or — with FC_TEST_DB=embedded in the environment — the
         * same Postgres version started as an ordinary process, for machines where Docker is not running.
         */
        fun start(): TestPg = if (System.getenv("FC_TEST_DB") == "embedded") {
            val pg = io.zonky.test.db.postgres.embedded.EmbeddedPostgres.builder().start()
            TestPg(pg.getJdbcUrl("postgres", "postgres"), "postgres", "postgres")
        } else PostgreSQLContainer("postgres:17-alpine").apply { start() }.let { TestPg(it.jdbcUrl, it.username, it.password) }
    }
}

/** One Postgres for the whole test JVM; each test gets an empty, migrated schema. */
object TestDb {
    private val pg = TestPg.start()

    /** Every call gets its own empty media folder. */
    fun config(maxMediaBytes: Long = 5_000_000, mediaQuotaBytes: Long = 50_000_000, mediaReserveBytes: Long = 0, maxPostBytes: Long = maxMediaBytes) = Config(
        dbUrl = pg.jdbcUrl, dbUser = pg.username, dbPassword = pg.password,
        mediaDir = java.nio.file.Files.createTempDirectory("fc-media").toFile().apply { deleteOnExit() }.path,
        maxMediaBytes = maxMediaBytes, maxPostBytes = maxPostBytes, mediaQuotaBytes = mediaQuotaBytes, mediaReserveBytes = mediaReserveBytes,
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
