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

    private ErrorText() {
    }

    /** The database is down, restarting, refusing connections, timing out or contended: worth trying again later. */
    public static boolean databaseUnreachable(Throwable e) {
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
