package edu.registration;

import java.net.URI;
import java.sql.*;
import java.util.Properties;
import java.util.concurrent.*;

/** Small bounded pool for a hosted PostgreSQL database that may close idle connections. */
final class PostgresPool implements AutoCloseable {
    private static final int SIZE = 10;
    private final BlockingQueue<Connection> idle = new LinkedBlockingQueue<>();
    private final Semaphore permits = new Semaphore(SIZE, true);
    private final String url;
    private final Properties login = new Properties();

    /** @param address a postgres://user:password@host/database address, as hosting providers supply it */
    PostgresPool(String address) {
        URI uri = URI.create(address);
        String[] user = uri.getRawUserInfo() == null ? new String[0] : uri.getRawUserInfo().split(":", 2);
        if (user.length != 2 || uri.getHost() == null) throw new IllegalArgumentException("DATABASE_URL must include a user, password, and host.");
        url = "jdbc:postgresql://" + uri.getHost() + ":" + (uri.getPort() < 0 ? 5432 : uri.getPort()) + uri.getPath();
        login.setProperty("user", decode(user[0]));
        login.setProperty("password", decode(user[1]));
        if (uri.getQuery() != null && uri.getQuery().contains("sslmode=require")) {
            // The database is reached over the internet, so check its certificate and name as well as encrypting.
            login.setProperty("sslmode", "verify-full");
            login.setProperty("sslfactory", "org.postgresql.ssl.DefaultJavaSSLFactory");
        }
        // Providers put a transaction pooler in front, which cannot keep prepared statements between transactions.
        login.setProperty("prepareThreshold", "0");
        login.setProperty("connectTimeout", "15");
        login.setProperty("socketTimeout", "60");
    }
    private static String decode(String value) {
        return java.net.URLDecoder.decode(value.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
    }

    static boolean handles(String address) {
        return address != null && address.matches("postgres(?:ql)?://.*");
    }

    /** Borrows a working connection that is inside a new transaction. */
    Connection borrow() throws SQLException {
        try {
            if (!permits.tryAcquire(10, TimeUnit.SECONDS)) throw new SQLException("No database connection is free", "55P03");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while waiting for the database", error);
        }
        try {
            for (Connection ready; (ready = idle.poll()) != null; quietlyClose(ready)) if (ready.isValid(3)) return ready;
            Connection fresh = DriverManager.getConnection(url, login);
            fresh.setAutoCommit(false);
            return fresh;
        } catch (SQLException | RuntimeException error) {
            permits.release();
            throw error;
        }
    }

    /** Returns a connection. Unfinished work is rolled back. */
    void giveBack(Connection connection) {
        try {
            connection.rollback();
            idle.add(connection);
        } catch (SQLException broken) {
            quietlyClose(connection);
        } finally { permits.release(); }
    }

    private static void quietlyClose(Connection connection) {
        try { connection.close(); } catch (SQLException ignored) { /* It is already unusable. */ }
    }

    @Override public void close() {
        for (Connection connection; (connection = idle.poll()) != null; ) quietlyClose(connection);
    }
}
