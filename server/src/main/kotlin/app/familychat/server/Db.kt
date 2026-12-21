package app.familychat.server

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection

class Db(config: Config) : AutoCloseable {
    private val ds = HikariDataSource(HikariConfig().apply {
        jdbcUrl = config.dbUrl
        username = config.dbUser
        password = config.dbPassword
        maximumPoolSize = 10
        isAutoCommit = false
    })

    /** Runs [block] in one transaction: committed on return, rolled back on any exception. */
    fun <T> tx(block: (Connection) -> T): T = ds.connection.use { c ->
        try {
            val r = block(c)
            c.commit()
            r
        } catch (e: Throwable) {
            runCatching { c.rollback() }
            throw e
        }
    }

    override fun close() = ds.close()
}
