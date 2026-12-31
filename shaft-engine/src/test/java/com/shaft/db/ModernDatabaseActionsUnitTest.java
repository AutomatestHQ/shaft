package com.shaft.db;

import com.shaft.driver.SHAFT;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class ModernDatabaseActionsUnitTest {

    record AccountRow(int id, String email) {
    }

    @Test
    void embeddedDatabaseTypesAndFactoriesWorkCleanly() throws Exception {
        // assert-justified: JUnit and Mockito assertions verify parameterized SQL binding and typed mappers.
        Assertions.assertNotNull(DatabaseActions.DatabaseType.SQLITE);
        Assertions.assertNotNull(DatabaseActions.DatabaseType.H2);

        DataSource dataSource = Mockito.mock(DataSource.class);
        Connection connection = Mockito.mock(Connection.class);
        PreparedStatement statement = Mockito.mock(PreparedStatement.class);
        ResultSet resultSet = Mockito.mock(ResultSet.class);
        ResultSetMetaData metaData = Mockito.mock(ResultSetMetaData.class);

        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.prepareStatement("SELECT id, email FROM accounts WHERE id = ?")).thenReturn(statement);
        Mockito.when(statement.executeQuery()).thenReturn(resultSet);
        Mockito.when(resultSet.getMetaData()).thenReturn(metaData);
        Mockito.when(metaData.getColumnCount()).thenReturn(2);
        Mockito.when(metaData.getColumnLabel(1)).thenReturn("id");
        Mockito.when(metaData.getColumnLabel(2)).thenReturn("email");
        Mockito.doReturn(true, false).when(resultSet).next();
        Mockito.when(resultSet.getObject(1)).thenReturn(9);
        Mockito.when(resultSet.getObject(2)).thenReturn("qa@shaft.dev");

        Assertions.assertNotNull(DatabaseActions.fromJdbcUrl("jdbc:h2:mem:test_url;DB_CLOSE_DELAY=-1", "", ""));
        Assertions.assertNotNull(SHAFT.DB.fromJdbcUrl("jdbc:h2:mem:test_url2;DB_CLOSE_DELAY=-1", "", ""));

        Driver fakeEmbeddedDriver = new Driver() {
            @Override
            public Connection connect(String url, Properties info) {
                return (url != null && (url.startsWith("jdbc:h2:mem:typed_h2_unit") || url.startsWith("jdbc:sqlite:app.db")))
                        ? connection
                        : null;
            }
            @Override public boolean acceptsURL(String url) { return url != null && (url.startsWith("jdbc:h2:mem:typed_h2_unit") || url.startsWith("jdbc:sqlite:app.db")); }
            @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) { return new DriverPropertyInfo[0]; }
            @Override public int getMajorVersion() { return 1; }
            @Override public int getMinorVersion() { return 0; }
            @Override public boolean jdbcCompliant() { return false; }
            @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
        };
        Mockito.doThrow(new SQLFeatureNotSupportedException("setNetworkTimeout unsupported"))
                .when(connection).setNetworkTimeout(Mockito.any(), Mockito.anyInt());
        Mockito.doReturn(true, false).when(resultSet).next();
        Mockito.when(resultSet.getObject(1)).thenReturn("Lin");
        DriverManager.registerDriver(fakeEmbeddedDriver);
        try {
            SHAFT.DB h2Typed = SHAFT.DB.getInstance(
                    DatabaseActions.DatabaseType.H2, "", "", "mem:typed_h2_unit", "", "");
            Assertions.assertEquals("Lin", h2Typed.queryForScalar("SELECT id, email FROM accounts WHERE id = ?", String.class).orElse(""));
            SHAFT.DB sqliteTyped = SHAFT.DB.getInstance(
                    DatabaseActions.DatabaseType.SQLITE, null, null, "app.db", null, null);
            Mockito.doReturn(true, false).when(resultSet).next();
            Mockito.when(resultSet.getObject(1)).thenReturn("Ada");
            Assertions.assertEquals("Ada", sqliteTyped.queryForScalar("SELECT id, email FROM accounts WHERE id = ?", String.class).orElse(""));
        } finally {
            DriverManager.deregisterDriver(fakeEmbeddedDriver);
        }

        Mockito.doReturn(true, false).when(resultSet).next();
        Mockito.when(resultSet.getObject(1)).thenReturn(9);
        Mockito.when(resultSet.getObject(2)).thenReturn("qa@shaft.dev");

        SHAFT.DB db = SHAFT.DB.fromDataSource(dataSource);
        List<AccountRow> rows = db.queryForList(
                "SELECT id, email FROM accounts WHERE id = ?", AccountRow.class, 9);

        Mockito.verify(statement).setObject(1, 9);
        Assertions.assertEquals(List.of(new AccountRow(9, "qa@shaft.dev")), rows);

        Mockito.doReturn(true, false).when(resultSet).next();
        Mockito.when(resultSet.getObject(1)).thenReturn(9L);
        Optional<Long> scalar = db.queryForScalar(
                "SELECT id, email FROM accounts WHERE id = ?", Long.class, 9);
        Assertions.assertEquals(Optional.of(9L), scalar);

        Mockito.when(connection.prepareStatement("UPDATE accounts SET active = ? WHERE id = ?")).thenReturn(statement);
        Mockito.when(statement.executeUpdate()).thenReturn(1);
        int updated = db.execute("UPDATE accounts SET active = ? WHERE id = ?", true, 9);
        Assertions.assertEquals(1, updated);

        Mockito.doReturn(true, false).when(resultSet).next();
        Mockito.when(resultSet.getObject(1)).thenReturn(9);
        Mockito.when(resultSet.getObject(2)).thenReturn("qa@shaft.dev");
        List<Map<String, Object>> mapRows = db.queryForMapList("SELECT id, email FROM accounts WHERE id = ?", 9);
        Assertions.assertEquals("qa@shaft.dev", mapRows.get(0).get("email"));
    }

    @Test
    void prepareStatementClosesStatementAndSuppressesCloseFailure() throws Exception {
        DataSource dataSource = Mockito.mock(DataSource.class);
        Connection connection = Mockito.mock(Connection.class);
        PreparedStatement statement = Mockito.mock(PreparedStatement.class);
        java.sql.SQLException bindFailure = new java.sql.SQLException("bind-failed");
        java.sql.SQLException closeFailure = new java.sql.SQLException("close-failed");
        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.prepareStatement("SELECT 1")).thenReturn(statement);
        Mockito.doThrow(bindFailure).when(statement).setObject(1, "bad");
        Mockito.doThrow(closeFailure).when(statement).close();

        SHAFT.DB db = SHAFT.DB.fromDataSource(dataSource);
        RuntimeException thrown = Assertions.assertThrows(
                RuntimeException.class, () -> db.queryForMapList("SELECT 1", "bad"));
        Mockito.verify(statement).close();
        Assertions.assertSame(closeFailure, thrown.getCause() == null ? null : thrown.getCause().getSuppressed()[0]);
    }

    @Test
    void selectResultsCanBeIteratedByTheCaller() throws Exception {
        DataSource dataSource = Mockito.mock(DataSource.class);
        Connection connection = Mockito.mock(Connection.class, Mockito.RETURNS_DEEP_STUBS);
        ResultSet driverResult = Mockito.mock(ResultSet.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.createStatement().executeQuery("SELECT name FROM users"))
                .thenReturn(driverResult);
        Mockito.when(connection.prepareStatement("SELECT name FROM users").executeQuery()).thenReturn(driverResult);
        Mockito.when(driverResult.getMetaData().getColumnCount()).thenReturn(1);
        Mockito.when(driverResult.getMetaData().getColumnName(1)).thenReturn("name");
        Mockito.when(driverResult.getMetaData().getColumnType(1)).thenReturn(Types.VARCHAR);
        Mockito.when(driverResult.getObject(1)).thenReturn("Ada", "Lin", "Ada", "Lin");
        Mockito.when(driverResult.next()).thenReturn(true, true, false, true, true, false);
        SHAFT.DB db = SHAFT.DB.fromDataSource(dataSource);

        Assertions.assertEquals(List.of("Ada", "Lin"), readNames(db.executeSelectQuery("SELECT name FROM users")));
        ResultSet selected = db.select("SELECT name FROM users");
        Assertions.assertEquals("Ada\nLin", db.getColumn("name"));
        Assertions.assertEquals("Lin", db.getRow("name", "Lin"));
        Assertions.assertEquals(List.of("Ada", "Lin"), readNames(selected));
    }

    @Test
    void queriesShouldRunOnADriverWithoutScrollableResults() throws Exception {
        DataSource dataSource = Mockito.mock(DataSource.class);
        Connection connection = Mockito.mock(Connection.class);
        Statement statement = Mockito.mock(Statement.class);
        ResultSet driverResult = Mockito.mock(ResultSet.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.createStatement()).thenReturn(statement);
        Mockito.when(connection.createStatement(Mockito.anyInt(), Mockito.anyInt()))
                .thenThrow(new SQLException("SQLite only supports TYPE_FORWARD_ONLY cursors"));
        Mockito.when(statement.executeUpdate(Mockito.anyString())).thenReturn(2);
        Mockito.when(statement.executeQuery("SELECT name FROM users")).thenReturn(driverResult);
        Mockito.when(driverResult.getMetaData().getColumnCount()).thenReturn(1);
        Mockito.when(driverResult.getMetaData().getColumnName(1)).thenReturn("name");
        Mockito.when(driverResult.getMetaData().getColumnType(1)).thenReturn(Types.VARCHAR);
        Mockito.when(driverResult.getObject(1)).thenReturn("Ada", "Lin");
        Mockito.when(driverResult.next()).thenReturn(true, true, false);
        SHAFT.DB db = SHAFT.DB.fromDataSource(dataSource);

        db.executeDDLStatement("CREATE TABLE users(name TEXT)");
        Assertions.assertEquals(2, db.executeInsertQuery("INSERT INTO users VALUES ('Ada'), ('Lin')"));
        Assertions.assertEquals(List.of("Ada", "Lin"), readNames(db.executeSelectQuery("SELECT name FROM users")));
        Assertions.assertEquals("Ada\nLin", db.getColumn("name"));
    }

    @Test
    void queriesShouldCloseStatementsAndResultSetsAndIgnoreUnsupportedTimeoutsWithNullMessage() throws Exception {
        DataSource dataSource = Mockito.mock(DataSource.class);
        Connection connection = Mockito.mock(Connection.class);
        Statement update = Mockito.mock(Statement.class);
        Statement select = Mockito.mock(Statement.class);
        Statement nullResultSelect = Mockito.mock(Statement.class);
        Statement failingTimeoutStmt = Mockito.mock(Statement.class);
        ResultSet driverResult = Mockito.mock(ResultSet.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.createStatement()).thenReturn(update, select, nullResultSelect, failingTimeoutStmt);
        Mockito.doThrow(new SQLFeatureNotSupportedException()).when(update).setQueryTimeout(Mockito.anyInt());
        Mockito.doThrow(new SQLFeatureNotSupportedException("custom driver timeout unsupported"))
                .when(select).setQueryTimeout(Mockito.anyInt());
        Mockito.doThrow(new SQLException("timeout failed")).when(failingTimeoutStmt).setQueryTimeout(Mockito.anyInt());
        Mockito.when(update.executeUpdate("DELETE FROM users")).thenReturn(3);
        Mockito.when(select.executeQuery("SELECT name FROM users")).thenReturn(driverResult);
        Mockito.when(nullResultSelect.executeQuery("SELECT empty FROM users")).thenReturn(null);
        Mockito.when(driverResult.getMetaData().getColumnCount()).thenReturn(1);
        SHAFT.DB db = SHAFT.DB.fromDataSource(dataSource);

        Assertions.assertEquals(3, db.executeDeleteQuery("DELETE FROM users"));
        db.executeSelectQuery("SELECT name FROM users");
        Assertions.assertEquals(0, db.getRowCount());
        Assertions.assertThrows(RuntimeException.class, () -> db.executeSelectQuery("SELECT empty FROM users"));
        Assertions.assertThrows(RuntimeException.class, () -> db.executeUpdateQuery("UPDATE users SET active = 1"));

        Mockito.verify(update).close();
        Mockito.verify(driverResult).close();
        Mockito.verify(select).close();
        Mockito.verify(nullResultSelect).close();
        Mockito.verify(failingTimeoutStmt).close();
        Mockito.verify(connection, Mockito.times(4)).close();
    }

    private static List<String> readNames(ResultSet result) throws SQLException {
        List<String> names = new ArrayList<>();
        while (result.next()) {
            names.add(result.getString(1));
        }
        return names;
    }
}
