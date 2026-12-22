package app.familychat.server

data class Config(
    val dbUrl: String,
    val dbUser: String,
    val dbPassword: String,
    val publicUrl: String = "https://chat.example.com",
    val bindHost: String = "127.0.0.1",
    val port: Int = 8080,
    val inviteTtlDays: Int = 7,
    val envelopeTtlDays: Int = 30,
    /** Where encrypted media files are kept. The default suits tests; the container sets FC_MEDIA_DIR to its volume. */
    val mediaDir: String = java.io.File(System.getProperty("java.io.tmpdir"), "familychat-media").path,
    val maxMediaBytes: Long = app.familychat.protocol.MAX_MEDIA_BLOB_BYTES,
    /** The most one request may carry, a whole small file or a piece of a large one. The web server in front allows a little more. */
    val maxPostBytes: Long = app.familychat.protocol.MAX_POST_BYTES,
    /** How much one member may have stored at a time, uploads on their way included (files disappear after [mediaTtlDays]). */
    val mediaQuotaBytes: Long = 5L * 1024 * 1024 * 1024,
    val mediaTtlDays: Int = 30,
    /** Uploads are refused while storing them would leave less than this much free on the disk that holds the files. */
    val mediaReserveBytes: Long = 2L * 1024 * 1024 * 1024,
    /** The call relay: its address as phones reach it, and the secret it shares with this server. No secret, no relay. */
    val turnHost: String? = null,
    val turnPort: Int = 3479,
    val turnSecret: String? = null,
    val turnTtlSeconds: Long = 6 * 3600,
    /** A folder with the app for download (`familychat.apk` and `version.json`); without it none is offered. */
    val appDir: String? = null,
) {
    override fun toString() = "Config(dbUrl=$dbUrl, publicUrl=$publicUrl, bindHost=$bindHost, port=$port)"

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): Config {
            fun need(k: String) = env[k]?.takeIf { it.isNotBlank() } ?: error("missing environment variable $k")
            return Config(
                dbUrl = need("FC_DB_URL"),
                dbUser = need("FC_DB_USER"),
                dbPassword = need("FC_DB_PASSWORD"),
                publicUrl = need("FC_PUBLIC_URL").trimEnd('/'),
                bindHost = env["FC_BIND_HOST"] ?: "127.0.0.1",
                port = env["FC_PORT"]?.toInt() ?: 8080,
                mediaDir = env["FC_MEDIA_DIR"]?.takeIf { it.isNotBlank() } ?: "/data/media",
                maxMediaBytes = env["FC_MEDIA_MAX_BYTES"]?.toLong() ?: app.familychat.protocol.MAX_MEDIA_BLOB_BYTES,
                maxPostBytes = env["FC_MEDIA_POST_MAX_BYTES"]?.toLong() ?: app.familychat.protocol.MAX_POST_BYTES,
                mediaQuotaBytes = env["FC_MEDIA_QUOTA_BYTES"]?.toLong() ?: 5L * 1024 * 1024 * 1024,
                mediaReserveBytes = env["FC_MEDIA_RESERVE_BYTES"]?.toLong() ?: 2L * 1024 * 1024 * 1024,
                turnHost = env["FC_TURN_HOST"]?.takeIf { it.isNotBlank() },
                turnPort = env["FC_TURN_PORT"]?.takeIf { it.isNotBlank() }?.toInt() ?: 3479,
                turnSecret = env["FC_TURN_SECRET"]?.takeIf { it.isNotBlank() },
                appDir = env["FC_APP_DIR"]?.takeIf { it.isNotBlank() },
            )
        }
    }
}
