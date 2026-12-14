package snowdrop.server

import io.ktor.server.engine.*
import io.ktor.server.netty.*

fun main() {
    val host = System.getenv("SNOWDROP_HOST")?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
    val port = System.getenv("SNOWDROP_PORT")?.toIntOrNull() ?: 8080
    val dbPath = System.getenv("SNOWDROP_DB_PATH")?.takeIf { it.isNotBlank() } ?: "data/snowdrop.db"

    val database = Database("jdbc:sqlite:$dbPath")
    val service = SnowdropService(database)
    val configuredAdminFromEnv =
        !System.getenv("SNOWDROP_ADMIN_ID").isNullOrBlank() &&
            !System.getenv("SNOWDROP_ADMIN_PASSWORD").isNullOrBlank()
    val initialAdmin = service.ensureInitialAdmin()

    if (initialAdmin != null) {
        if (configuredAdminFromEnv) {
            println("눈꽃편지 최초 관리자 계정을 환경변수 설정으로 만들었어요. (식별자: ${initialAdmin.userId})")
        } else {
            println("==========================================================")
            println(" 눈꽃편지 최초 관리자 계정이 만들어졌어요.")
            println(" 식별자: ${initialAdmin.userId}")
            println(" ID: ${initialAdmin.loginId}")
            println(" 비밀번호: ${initialAdmin.password}")
            println(" (data/initial-admin.txt 파일에도 적어 두었어요.)")
            println("==========================================================")
        }
    }

    val scheduler = ModerationScheduler(service.moderationRunner)
    scheduler.start()
    Runtime.getRuntime().addShutdownHook(Thread { scheduler.stop() })

    embeddedServer(Netty, port = port, host = host) {
        configureSnowdropModule(service)
    }.start(wait = true)
}
