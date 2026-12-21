package aletheia.webserver

import aletheia.model.identifier.Identifier
import aletheia.model.statement.RootContext
import aletheia.model.term.TauTerm
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceConfiguration
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager
import java.io.File

/**
 * A separate writer process for the tests: opens (creating it if needed) a
 * database read-write and obeys commands from stdin, one per line:
 * `add <identifier>` adds an identified root context; `quit` closes and exits.
 * Answers `ready` once open and `ok` after each command.
 */
object TestWriter {
    @JvmStatic
    fun main(args: Array<String>) {
        val pm = BerkeleyDBPersistenceManager(BerkeleyDBPersistenceConfiguration().also {
            it.dbFile = File(args[0])
            it.isAllowCreate = true
            it.isReadOnly = false
        })
        println("ready")
        System.out.flush()
        try {
            for (line in generateSequence(::readLine)) {
                val (cmd, arg) = (line.trim().split(' ', limit = 2) + "").let { it[0] to it[1] }
                when (cmd) {
                    "add" -> pm.beginTransaction().use { tx ->
                        RootContext.create(pm, tx, TauTerm.instance).identify(tx, Identifier.parse(arg))
                        tx.commit()
                    }
                    "quit" -> break
                }
                println("ok")
                System.out.flush()
            }
        } finally {
            pm.close()
        }
    }
}
