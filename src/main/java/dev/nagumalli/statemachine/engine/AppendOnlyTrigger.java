package dev.nagumalli.statemachine.engine;

import java.sql.Connection;
import java.sql.SQLException;
import org.h2.api.Trigger;

/** Database-level guarantee that transition_log is never rewritten. */
public class AppendOnlyTrigger implements Trigger {

    @Override
    public void fire(Connection conn, Object[] oldRow, Object[] newRow) throws SQLException {
        throw new SQLException("transition_log is append-only");
    }
}
