package com.example.toiletapi.toilet;

import com.example.toiletapi.quality.repository.ToiletDisplayGroupRepository;
import com.example.toiletapi.review.ReviewConfiguration.ReviewSettings;
import com.example.toiletapi.review.ReviewController;
import com.example.toiletapi.review.ReviewRepository;
import com.example.toiletapi.review.ReviewService;
import com.example.toiletapi.toilet.controller.ToiletController;
import com.example.toiletapi.toilet.model.Toilet;
import com.example.toiletapi.toilet.repository.ToiletRepository;
import com.example.toiletapi.toilet.service.ToiletService;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Standalone, short-lived, loopback-only public reads. No application context or startup hooks. */
public final class MapLivePreviewServer {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BASE = "/api/v1/toilets/";
    private static final Set<String> BOUNDS = Set.of("southLat", "northLat", "westLng", "eastLng");
    private static final Set<String> PATHS = Set.of(BASE + "map-cell", BASE + "map-cell-points", BASE + "reviews/summaries");

    public static void main(String[] args) {
        java.util.logging.LogManager.getLogManager().reset();
        if (org.slf4j.LoggerFactory.getLogger("ROOT") instanceof ch.qos.logback.classic.Logger root)
            root.setLevel(ch.qos.logback.classic.Level.OFF);
        try {
            if (args.length != 0) throw new IllegalArgumentException();
            start(System.getenv());
        } catch (Exception | LinkageError unavailable) {
            System.err.println("MAP_PREVIEW_UNAVAILABLE");
            System.exit(1);
        }
    }

    static final class Access {
        private final byte[] key;
        private final Instant expires;
        private final int port;

        Access(Map<String, String> env, Instant now) {
            String token = env.getOrDefault("MAP_PREVIEW_TOKEN", "");
            if (!token.matches("[a-fA-F0-9]{64}")) throw new IllegalArgumentException();
            key = token.getBytes(StandardCharsets.US_ASCII);
            expires = Instant.parse(env.get("MAP_PREVIEW_EXPIRES_AT"));
            port = Integer.parseInt(env.get("MAP_PREVIEW_PORT"));
            if (!expires.isAfter(now) || expires.isAfter(now.plusSeconds(7200)) || port < 1024 || port > 65535)
                throw new IllegalArgumentException();
        }

        int status(String method, URI uri, List<String> supplied, Instant now) {
            if (supplied == null || supplied.size() != 1 ||
                    !MessageDigest.isEqual(key, supplied.getFirst().getBytes(StandardCharsets.US_ASCII))) return 401;
            if (!expires.isAfter(now)) return 410;
            if (!"GET".equals(method)) return 405;
            if (uri.isAbsolute() || uri.getRawAuthority() != null || !PATHS.contains(uri.getRawPath())) return 404;
            return 200;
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
        config.setMaximumPoolSize(4);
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
    private static final class Reader extends DelegatingDataSource {
        Reader(HikariDataSource pool) { super(pool); }

        @Override public Connection getConnection() throws SQLException {
            var connection = super.getConnection();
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

    // These paths bind every value. Accept only the bounded repository SELECT shapes.
    static boolean permits(String sql) {
        String query = sql.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        if (!query.startsWith("select ") || query.contains(";") || query.contains("/*") || query.contains("--")
                || query.contains(" into ") || query.contains(" union ") || query.contains(" for update")) return false;
        if (query.startsWith("select t.toilet_id as id, ") && query.contains(" from toilet t left join toilet_opening_hours "))
            return query.endsWith("where t.visibility_status='visible' and t.latitude between ? and ? and t.longitude between ? and ?");
        if (query.startsWith("select m.toilet_id, g.group_id, ") && query.contains(" from toilet_display_group_member m "))
            return query.contains(" where m.toilet_id in (?") && query.endsWith(" and t.longitude = g.longitude");
        if (query.startsWith("select tr.toilet_id,tr.locale,tr.name from toilet_translation tr "))
            return query.contains(" where tr.toilet_id in (?") && query.endsWith(" order by tr.toilet_id,tr.locale");
        return query.startsWith("select t.toilet_id, count(r.review_id), avg(r.satisfaction), ")
                && query.contains(" where t.visibility_status = 'visible' and t.toilet_id in (?")
                && query.endsWith(" group by t.toilet_id order by t.toilet_id")
                && query.chars().filter(c -> c == '?').count() <= 20;
    }

    private static Connection guarded(Connection delegate) {
        return (Connection) Proxy.newProxyInstance(MapLivePreviewServer.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "createStatement", "prepareCall", "unwrap", "setCatalog", "setSchema" ->
                                throw new SQLException("Read-only access required");
                        case "prepareStatement" -> {
                            if (!permits((String) args[0])) throw new SQLException("Read-only access required");
                        }
                        // Spring resets the connection at transaction cleanup. Keep the pool permanently read-only.
                        case "setReadOnly" -> { if (Boolean.FALSE.equals(args[0])) return null; }
                    }
                    try { return method.invoke(delegate, args); }
                    catch (InvocationTargetException failure) { throw failure.getCause(); }
                });
    }

    private static void start(Map<String, String> env) throws Exception {
        var access = new Access(env, Instant.now());
        try (var pool = new HikariDataSource(reader(env))) {
            var source = new Reader(pool);
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setManagedTypes(PersistenceManagedTypes.of(Toilet.class.getName()));
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.show_sql", "false",
                    "hibernate.boot.allow_jdbc_metadata_access", "false",
                    "hibernate.dialect", "org.hibernate.dialect.MySQLDialect"));
            try (var checked = source.getConnection()) {
                if (!checked.isReadOnly()) throw new SQLException();
            }
            factory.afterPropertiesSet();
            try {
                var emf = factory.getObject();
                var transaction = new TransactionTemplate(new JpaTransactionManager(emf));
                transaction.setReadOnly(true);
                transaction.setTimeout(8);
                var repository = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf))
                        .getRepository(ToiletRepository.class);
                var jdbc = new JdbcTemplate(source);
                var named = new NamedParameterJdbcTemplate(jdbc);
                // No authentication, write, detail, or snapshot service is reachable from these three routes.
                var toilets = new ToiletController(new ToiletService(repository, new ToiletDisplayGroupRepository(named),
                        null, new ToiletTranslationService(new ToiletTranslationRepository(named))), null);
                var reviews = new ReviewController(new ReviewService(new ReviewRepository(jdbc), null,
                        new ReviewSettings(true, 60, 10), Clock.systemUTC(), null));
                serve(access, transaction, toilets, reviews);
            } finally {
                factory.destroy();
            }
        }
    }

    private static void serve(Access access, TransactionTemplate transaction, ToiletController toilets,
                              ReviewController reviews) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", access.port), 8);
        var threads = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.AbortPolicy());
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            try (exchange) {
                int status = access.status(exchange.getRequestMethod(), exchange.getRequestURI(),
                        exchange.getRequestHeaders().get("X-Map-Preview-Key"), Instant.now());
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                if (status == 200) {
                    try {
                        var operation = parse(exchange.getRequestURI());
                        var reply = transaction.execute(ignored -> operation.apply(toilets, reviews));
                        body = JSON.writeValueAsBytes(reply.getBody());
                        reply.getHeaders().forEach((key, values) -> exchange.getResponseHeaders().put(key, values));
                    } catch (IllegalArgumentException invalid) {
                        status = 400;
                    } catch (Exception unavailable) {
                        status = 503;
                    }
                }
                send(exchange, status, body);
            }
        });
        try {
            if (!access.expires.isAfter(Instant.now())) throw new IllegalStateException();
            server.start();
            System.out.println("MAP_PREVIEW_READY");
            Thread.sleep(Duration.between(Instant.now(), access.expires));
        } finally {
            server.stop(0);
            threads.shutdownNow();
        }
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Cache-Control", "private, no-store");
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    static BiFunction<ToiletController, ReviewController, ResponseEntity<?>> parse(URI uri) {
        String raw = uri.getRawQuery();
        if (raw == null || raw.length() > 512) throw new IllegalArgumentException();
        var query = new HashMap<String, String>();
        for (String item : raw.split("&", -1)) {
            int separator = item.indexOf('=');
            if (separator < 1 || query.put(item.substring(0, separator),
                    URLDecoder.decode(item.substring(separator + 1), StandardCharsets.UTF_8)) != null)
                throw new IllegalArgumentException();
        }
        String path = uri.getRawPath();
        if (path.equals(BASE + "reviews/summaries")) {
            if (!query.keySet().equals(Set.of("ids")) ||
                    !query.get("ids").matches("[1-9][0-9]{0,18}(,[1-9][0-9]{0,18}){0,19}"))
                throw new IllegalArgumentException();
            var ids = Arrays.stream(query.get("ids").split(",")).map(Long::valueOf).toList();
            return (toilets, reviews) -> ResponseEntity.ok(reviews.summaries(ids));
        }
        if (path.equals(BASE + "map-cell")) {
            if (!"true".equals(query.remove("batch"))) throw new IllegalArgumentException();
        } else if (!path.equals(BASE + "map-cell-points")) throw new IllegalArgumentException();
        if (!query.keySet().equals(BOUNDS)) throw new IllegalArgumentException();
        var south = coordinate(query.get("southLat"));
        var north = coordinate(query.get("northLat"));
        var west = coordinate(query.get("westLng"));
        var east = coordinate(query.get("eastLng"));
        return path.equals(BASE + "map-cell")
                ? (toilets, reviews) -> ResponseEntity.ok(toilets.getMapCellBatch(south, north, west, east))
                : (toilets, reviews) -> toilets.getMapCellPoints(south, north, west, east);
    }

    private static BigDecimal coordinate(String value) {
        if (!value.matches("[0-9]{1,3}(\\.[0-9]{1,8})?")) throw new IllegalArgumentException();
        return new BigDecimal(value);
    }
}
