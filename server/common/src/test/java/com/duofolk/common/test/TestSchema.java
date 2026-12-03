package com.duofolk.common.test;

import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.JdbcDatabaseContainer;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;

/** Creates a service schema from server/sql, the same script deployments run. */
public final class TestSchema {
    private TestSchema() {}

    public static void apply(DataSource source, String database) {
        new ResourceDatabasePopulator(new FileSystemResource(script(database))).execute(source);
    }

    public static void apply(JdbcDatabaseContainer<?> mysql, String database) {
        apply(new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()), database);
    }

    private static Path script(String database) {
        // Maven runs tests from the module directory, a sibling of server/sql.
        for (Path directory = Path.of("").toAbsolutePath(); directory != null; directory = directory.getParent()) {
            Path candidate = directory.resolve("sql").resolve(database + ".sql");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Cannot find server/sql/" + database + ".sql");
    }
}
