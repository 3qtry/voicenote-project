package com.example.voicenote.server.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection

class ServerDatabase(
    private val dataSource: HikariDataSource,
    val database: Database
) : Closeable {

    suspend fun <T> dbQuery(block: Transaction.() -> T): T = withContext(Dispatchers.IO) {
        transaction(database) {
            block()
        }
    }

    override fun close() {
        TransactionManager.closeAndUnregister(database)
        dataSource.close()
    }

    companion object {
        fun openSqlite(dbPath: Path): ServerDatabase {
            dbPath.parent?.let { Files.createDirectories(it) }

            val hikariConfig = HikariConfig().apply {
                jdbcUrl = "jdbc:sqlite:${dbPath.toAbsolutePath()}"
                driverClassName = "org.sqlite.JDBC"
                // Единственное соединение на пул для SQLite + WAL исключает SQLITE_BUSY при конкурентных записях
                maximumPoolSize = 1
                isAutoCommit = false
                transactionIsolation = "TRANSACTION_SERIALIZABLE"
                addDataSourceProperty("journal_mode", "WAL")
                addDataSourceProperty("synchronous", "NORMAL")
                addDataSourceProperty("foreign_keys", "true")
                addDataSourceProperty("busy_timeout", "5000")
                poolName = "voicenote-sqlite"
            }

            val dataSource = HikariDataSource(hikariConfig)
            val database = Database.connect(dataSource)
            TransactionManager.managerFor(database)?.defaultIsolationLevel = Connection.TRANSACTION_SERIALIZABLE

            transaction(database) {
                SchemaUtils.create(
                    UsersTable,
                    SessionsTable,
                    NotesTable,
                    TransitAudioTable
                )
            }

            return ServerDatabase(dataSource = dataSource, database = database)
        }
    }
}
