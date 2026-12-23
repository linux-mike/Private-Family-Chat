package app.familychat.server

object Migrations {
    private val files = listOf("V1__init.sql", "V2__media.sql", "V3__media_readers.sql", "V4__last_seen.sql", "V5__blocks.sql", "V6__media_uploads.sql", "V7__media_expiry.sql")

    fun run(db: Db) = db.tx { c ->
        c.createStatement().use { st ->
            st.execute("SELECT pg_advisory_xact_lock(726001)")
            st.execute("CREATE TABLE IF NOT EXISTS schema_version (version int PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())")
        }
        val applied = c.createStatement().use { st ->
            st.executeQuery("SELECT COALESCE(max(version), 0) FROM schema_version").use { it.next(); it.getInt(1) }
        }
        files.forEachIndexed { i, name ->
            val version = i + 1
            if (version > applied) {
                val sql = Migrations::class.java.getResource("/db/$name")?.readText() ?: error("missing migration $name")
                c.createStatement().use { it.execute(sql) }
                c.prepareStatement("INSERT INTO schema_version (version) VALUES (?)").use { it.setInt(1, version); it.executeUpdate() }
            }
        }
    }
}
