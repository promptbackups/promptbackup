package com.kvn.promptstore.web;

import java.net.ConnectException;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/** The plain sentences for failures that aren't the caller's fault, shared by the REST API and the MCP tools. */
public final class ErrorText {

    public static final String UNEXPECTED = "PromptBackup ran into an unexpected problem and could not finish this. "
            + "Try again; if it keeps happening, the app's log has the details.";

    public static final String DATABASE_DOWN = "PromptBackup's database is not reachable or is busy right now, so "
            + "this could not be done. Try again in a moment.";

    /**
     * Only ever read from a PromptBackup that is still running: an installed one ends when its memory runs out
     * ({@code -XX:+ExitOnOutOfMemoryError}, then Windows starts it again) and answers nothing.
     */
    public static final String OUT_OF_MEMORY = "PromptBackup ran out of memory, so this could not be finished. Try "
            + "again; if it keeps happening, the app's log has the details.";

    /**
     * PostgreSQL itself ran out of memory (SQLSTATE 53200: its own memory, or its lock table, which is a few thousand
     * locks for all connections together): the database answers, so never "not reachable".
     */
    public static final String DATABASE_OUT_OF_MEMORY = "PromptBackup's database ran out of memory, so this could "
            + "not be done. Try again in a moment; if it keeps happening, the app's log has the details.";

    private ErrorText() {
    }

    /**
     * The app ran out of memory on the way: also when the database driver noticed it while reading results (and said
     * so as a lost connection or a resource failure).
     */
    public static boolean outOfMemory(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof OutOfMemoryError) {
                return true;
            }
        }
        return false;
    }

    /**
     * The database ran out of memory (SQLSTATE 53200): never when the app did ({@link #outOfMemory}), which the
     * driver reports with the same SQLSTATE.
     */
    public static boolean databaseOutOfMemory(Throwable e) {
        if (outOfMemory(e)) {
            return false;
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && "53200".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The database is down, restarting, refusing connections, timing out or contended: worth trying again later.
     * Never when the app or the database ran out of memory ({@link #outOfMemory}, {@link #databaseOutOfMemory}),
     * whatever the driver and Spring made of it.
     */
    public static boolean databaseUnreachable(Throwable e) {
        if (outOfMemory(e) || databaseOutOfMemory(e)) {
            return false;
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof DataAccessResourceFailureException || t instanceof TransientDataAccessException
                    || t instanceof RecoverableDataAccessException || t instanceof CannotCreateTransactionException
                    || t instanceof ConnectException || t instanceof SQLTransientConnectionException
                    || t instanceof SQLNonTransientConnectionException) {
                return true;
            }
            if (t instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) {
                return true; // SQLState class 08: connection exception
            }
        }
        return false;
    }
}
