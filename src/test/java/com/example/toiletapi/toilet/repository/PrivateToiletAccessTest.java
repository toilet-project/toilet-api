package com.example.toiletapi.toilet.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class PrivateToiletAccessTest {
    @Test void grantAppliesToOneActiveOwnerAndOneVisibilityVersionOnly() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:private_access;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(source);
        db.execute("CREATE TABLE app_user(user_id BIGINT PRIMARY KEY, status VARCHAR(24), auth_version BIGINT)");
        db.execute("CREATE TABLE toilet(toilet_id BIGINT PRIMARY KEY, visibility_status VARCHAR(24), visibility_version BIGINT)");
        var ddl = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V56__toilet_private_access.sql"));
        ddl.execute(source);
        db.update("INSERT INTO app_user VALUES(1,'ACTIVE',4),(2,'ACTIVE',4)");
        db.update("INSERT INTO toilet VALUES(11,'HIDDEN_PRIVATE',3),(12,'VISIBLE',3),(13,'HIDDEN_TEMPORARY',3),"
                + "(14,'HIDDEN_PRIVATE',5),(15,'HIDDEN_PRIVATE',3)");
        db.update("INSERT INTO toilet_private_access VALUES(11,1,3),(12,1,3),(13,1,3),(14,1,3)");
        ddl.execute(source);
        assertThrows(DataIntegrityViolationException.class,
                () -> db.update("INSERT INTO toilet_private_access VALUES(11,2,3)"));
        var query = ToiletRepository.class.getMethod("findPrivateForOwner", long.class, long.class)
                .getAnnotation(Query.class).value();
        var named = new NamedParameterJdbcTemplate(db);
        java.util.function.BiFunction<Long, Long, List<Long>> ids = (user, version) -> named.query(
                query, Map.of("userId", user, "authVersion", version), (rs, i) -> rs.getLong("toilet_id"));
        assertEquals(List.of(11L), ids.apply(1L, 4L));
        assertTrue(ids.apply(2L, 4L).isEmpty());
        assertTrue(ids.apply(1L, 3L).isEmpty());
        db.update("UPDATE app_user SET status='WITHDRAWN' WHERE user_id=1");
        assertTrue(ids.apply(1L, 4L).isEmpty());
        db.update("DELETE FROM toilet WHERE toilet_id=11");
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM toilet_private_access", Integer.class));
        db.update("DELETE FROM app_user WHERE user_id=1");
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM toilet_private_access", Integer.class));
    }
}
