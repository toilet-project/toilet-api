package com.example.toiletapi.toilet;

import com.example.toiletapi.engagement.EngagementConfiguration;
import com.example.toiletapi.growth.GrowthService;
import com.example.toiletapi.growth.PublicGrowthRankingRepository;
import com.geupddong.growth.GrowthLevelPolicy;
import com.example.toiletapi.review.ReviewConfiguration;
import com.example.toiletapi.toilet.service.PopularToiletService;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import tools.jackson.databind.json.JsonMapper;

/** Two public rankings only. No application context, session, account lookup or write path. */
public final class HomeRankLivePreviewServer {
    private static final String RANKING = "/api/v1/growth/ranking";
    private static final String POPULAR = "/api/v1/toilets/popular";
    private static final Set<String> PATHS = Set.of(RANKING, POPULAR);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final byte[] EMPTY = "{}".getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) {
        java.util.logging.LogManager.getLogManager().reset();
        if (org.slf4j.LoggerFactory.getLogger("ROOT") instanceof ch.qos.logback.classic.Logger root)
            root.setLevel(ch.qos.logback.classic.Level.OFF);
        try {
            if (args.length != 0) throw new IllegalArgumentException();
            start(System.getenv());
        } catch (Exception | LinkageError unavailable) {
            System.err.println("HOME_PREVIEW_UNAVAILABLE");
            diagnostic(unavailable);
            System.exit(1);
        }
    }

    // Class names and SQL states only. Driver messages can include connection details.
    private static void diagnostic(Throwable failure) {
        for (int i = 0; failure != null && i < 5; i++, failure = failure.getCause()) {
            System.err.println(failure.getClass().getSimpleName());
            if (failure instanceof SQLException sql) System.err.println("SQL_STATE_" + sql.getSQLState());
        }
    }

    static final class Access {
        private final byte[] key;
        private final Instant expires;
        private final int port;

        Access(Map<String, String> env, Instant now) {
            String token = env.getOrDefault("HOME_PREVIEW_TOKEN", "");
            if (!token.matches("[a-fA-F0-9]{64}")) throw new IllegalArgumentException();
            key = token.getBytes(StandardCharsets.US_ASCII);
            expires = Instant.parse(env.get("HOME_PREVIEW_EXPIRES_AT"));
            port = Integer.parseInt(env.get("HOME_PREVIEW_PORT"));
            if (!expires.isAfter(now) || expires.isAfter(now.plusSeconds(7200)) || port < 1024 || port > 65535)
                throw new IllegalArgumentException();
        }

        int status(String method, URI uri, List<String> supplied, Instant now) {
            if (supplied == null || supplied.size() != 1 ||
                    !MessageDigest.isEqual(key, supplied.getFirst().getBytes(StandardCharsets.US_ASCII))) return 401;
            if (!expires.isAfter(now)) return 410;
            if (!"GET".equals(method)) return 405;
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawFragment() != null
                    || !PATHS.contains(uri.getRawPath())) return 404;
            String query = uri.getRawQuery();
            if (RANKING.equals(uri.getRawPath())) return query == null ? 200 : 400;
            return query != null && query.matches("sigunguCode=[0-9]{5}") ? 200 : 400;
        }
    }

    static HikariConfig reader(Map<String, String> env) {
        String host = env.getOrDefault("TOILET_READER_HOST", "");
        String db = env.getOrDefault("TOILET_READER_DATABASE", "");
        String user = env.getOrDefault("TOILET_READER_USERNAME", "");
        String password = env.getOrDefault("TOILET_READER_PASSWORD", "");
        int port = Integer.parseInt(env.get("TOILET_READER_PORT"));
        if (!host.matches("[a-zA-Z0-9.-]{1,253}") || !db.matches("[a-zA-Z0-9_]{1,64}")
                || user.isBlank() || user.equalsIgnoreCase("root") || password.isBlank() || port < 1 || port > 65535)
            throw new IllegalArgumentException();
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + db);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(3);
        config.setMinimumIdle(1);
        config.setReadOnly(true);
        config.setConnectionTimeout(4000);
        config.addDataSourceProperty("connectTimeout", "3000");
        config.addDataSourceProperty("socketTimeout", "6000");
        config.addDataSourceProperty("allowMultiQueries", "false");
        config.addDataSourceProperty("allowLoadLocalInfile", "false");
        config.addDataSourceProperty("readOnlyPropagatesToServer", "true");
        config.addDataSourceProperty("connectionTimeZone", "+09:00");
        config.addDataSourceProperty("forceConnectionTimeZoneToSession", "true");
        return config;
    }

    /** Verify MySQL's native transaction mode on every checkout, before any repository code. */
    static final class Reader extends AbstractDataSource {
        private final DataSource pool;
        Reader(DataSource pool) { this.pool = pool; }

        @Override public Connection getConnection() throws SQLException {
            var connection = pool.getConnection();
            try (var statement = connection.createStatement()) {
                if (!connection.getAutoCommit() || !connection.isReadOnly()) throw new SQLException();
                statement.execute("SET SESSION TRANSACTION READ ONLY");
                statement.execute("SET SESSION MAX_EXECUTION_TIME=4000");
                try (var result = statement.executeQuery("SELECT @@session.transaction_read_only")) {
                    if (!result.next() || result.getInt(1) != 1) throw new SQLException();
                }
                return guarded(connection);
            } catch (SQLException | RuntimeException failure) {
                connection.close();
                throw failure;
            }
        }

        @Override public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLException();
        }
    }

    // Pin the reviewed, whitespace-normalized PreparedStatement text. Fail closed
    // on repository changes, including added fields in the public projections.
    private static final String TOP = "5f8070bafce644dc04a545002df6964c1afd542dad9d7479b19e307aa33f8032";
    private static final String DISTRICT = "91d0fc7fe31bcc15ac77aa536b5ecb36407dbf01d995917cb16fa0568caaf188";
    private static final String NAMES = "3a4b2e4ca6be226676b8d5ceb2342514e6f584474777ac552deab0311a774417";

    static boolean permits(String sql) {
        if (sql == null || sql.length() > 5000) return false;
        String query = sql.replaceAll("\\s+", " ").trim();
        if (query.startsWith("SELECT t.toilet_id, t.name, ko.name AS source_name, ")) {
            // NamedParameterJdbcTemplate expands between 1 and 30 public IDs.
            query = query.replaceFirst(" IN \\(\\?(?:, ?\\?){0,29}\\)", " IN (?)");
            return digest(query).equals(NAMES);
        }
        String hash = digest(query);
        return hash.equals(TOP) || hash.equals(DISTRICT);
    }

    private static String digest(String query) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(query.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException failure) { throw failure.getCause(); }
    }

    private static Connection guarded(Connection connection) {
        var loader = HomeRankLivePreviewServer.class.getClassLoader();
        return (Connection) Proxy.newProxyInstance(loader, new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "close", "isClosed", "isReadOnly", "getAutoCommit" -> invoke(connection, method, args);
                // Spring determines the SQL type for the anonymous viewer's null parameter.
                case "getMetaData" -> Proxy.newProxyInstance(loader, new Class<?>[]{DatabaseMetaData.class},
                        (ignored, meta, values) -> switch (meta.getName()) {
                            case "getDriverName", "getDatabaseProductName" -> invoke(connection.getMetaData(), meta, values);
                            default -> throw new SQLException();
                        });
                case "prepareStatement" -> {
                    if (args.length != 1 || !permits((String) args[0])) throw new SQLException();
                    var statement = connection.prepareStatement((String) args[0]);
                    yield Proxy.newProxyInstance(loader, new Class<?>[]{PreparedStatement.class},
                            (ignored, operation, values) -> switch (operation.getName()) {
                                case "getConnection" -> proxy;
                                case "executeQuery" -> {
                                    if (values != null && values.length != 0) throw new SQLException();
                                    yield statement.executeQuery();
                                }
                                case "setString", "setLong", "setBoolean", "setDate", "setNull", "setObject",
                                        "getParameterMetaData", "getWarnings", "clearWarnings", "close" ->
                                        invoke(statement, operation, values);
                                default -> throw new SQLException();
                            });
                }
                default -> throw new SQLException();
            };
        });
    }

    static final class PublicReads {
        // A temporary preview must never use the production nickname projection. Retire
        // this legacy, masked read automatically when the optional policy is deployed.
        private static final String MASKED_TOP = """
                SELECT ROW_NUMBER() OVER (ORDER BY total_xp DESC, user_id ASC) AS position, total_xp,
                       CASE WHEN TRIM(display_name) REGEXP '^[가-힣A-Za-zぁ-んァ-ヺ一-龥]{2,30}$'
                            THEN CONCAT(LEFT(TRIM(display_name), 1), '**') ELSE '사용자' END AS nickname
                FROM (
                    SELECT u.user_id, u.display_name, COALESCE(g.total_xp, 0) AS total_xp
                    FROM app_user u LEFT JOIN growth_account g ON g.user_id = u.user_id
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (SELECT 1 FROM policy_document WHERE policy_key = 'RANKING_PUBLICATION')
                      AND EXISTS (SELECT 1 FROM growth_policy_snapshot WHERE policy_version = ?)
                    ORDER BY total_xp DESC, u.user_id ASC LIMIT 10
                ) leaders
                ORDER BY total_xp DESC, user_id ASC
                """;
        private final JdbcTemplate jdbc;
        private final PopularToiletService popular;

        PublicReads(DataSource source) {
            jdbc = new JdbcTemplate(source);
            var named = new NamedParameterJdbcTemplate(jdbc);
            // Only aggregate reads use this instance. Never load production identity secrets.
            popular = new PopularToiletService(named,
                    new ToiletTranslationService(new ToiletTranslationRepository(named)), Clock.systemUTC(),
                    new EngagementConfiguration.Settings(true, UUID.randomUUID().toString(), Set.of()),
                    new ReviewConfiguration.ReviewSettings(true, 60, 10));
        }

        byte[] read(URI uri) {
            if (RANKING.equals(uri.getRawPath())) {
                var items = jdbc.query(MASKED_TOP, (rs, row) -> new PublicGrowthRankingRepository.Item(
                        rs.getLong("position"), GrowthLevelPolicy.level(rs.getLong("total_xp")),
                        rs.getString("nickname"), false), GrowthService.POLICY_VERSION);
                return JSON.writeValueAsBytes(new PublicGrowthRankingRepository.Ranking(items, null));
            }
            if (!POPULAR.equals(uri.getRawPath())) throw new IllegalArgumentException();
            return JSON.writeValueAsBytes(popular.popular(uri.getRawQuery().substring("sigunguCode=".length())));
        }
    }

    private static void start(Map<String, String> env) throws Exception {
        Instant now = Instant.now();
        var access = new Access(env, now);
        long deadline = System.nanoTime() + Duration.between(now, access.expires).toNanos();
        try (var pool = new HikariDataSource(reader(env))) {
            var reader = new Reader(pool);
            try (var checked = reader.getConnection()) {
                if (!checked.isReadOnly()) throw new SQLException();
            }
            var reads = new PublicReads(reader);
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", access.port), 8);
            var threads = new ThreadPoolExecutor(3, 3, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.AbortPolicy());
            server.setExecutor(threads);
            server.createContext("/", exchange -> handle(exchange, access, reads));
            try {
                if (!access.expires.isAfter(Instant.now())) throw new IllegalStateException();
                server.start();
                System.out.println("HOME_PREVIEW_READY");
                TimeUnit.NANOSECONDS.sleep(deadline - System.nanoTime());
            } finally {
                server.stop(0);
                threads.shutdownNow();
            }
        }
    }

    private static void handle(HttpExchange exchange, Access access, PublicReads reads) throws IOException {
        try (exchange) {
            int status = access.status(exchange.getRequestMethod(), exchange.getRequestURI(),
                    exchange.getRequestHeaders().get("X-Home-Preview-Key"), Instant.now());
            byte[] body = EMPTY;
            if (status == 200) {
                try { body = reads.read(exchange.getRequestURI()); }
                catch (RuntimeException unavailable) { diagnostic(unavailable); status = 503; }
            }
            if (!access.expires.isAfter(Instant.now())) { status = 410; body = EMPTY; }
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "private, no-store");
            headers.set("X-Robots-Tag", "noindex, nofollow");
            headers.set("Content-Type", "application/json; charset=utf-8");
            headers.set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
