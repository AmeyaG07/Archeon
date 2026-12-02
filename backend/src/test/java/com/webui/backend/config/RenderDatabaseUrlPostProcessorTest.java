package com.webui.backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

class RenderDatabaseUrlPostProcessorTest {

    private final RenderDatabaseUrlPostProcessor processor = new RenderDatabaseUrlPostProcessor();

    @Test
    void convertsRenderPostgresUrlWithoutExplicitPort() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DATABASE_URL", "postgresql://archeon_user:p%40ssword123@dpg-xyz-a.oregon-postgres.render.com/archeon_db");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://dpg-xyz-a.oregon-postgres.render.com:5432/archeon_db",
                env.getProperty("SPRING_DATASOURCE_URL"));
        assertEquals("archeon_user", env.getProperty("SPRING_DATASOURCE_USERNAME"));
        assertEquals("p@ssword123", env.getProperty("SPRING_DATASOURCE_PASSWORD"));
        assertEquals("org.postgresql.Driver", env.getProperty("SPRING_DATASOURCE_DRIVER"));
    }

    @Test
    void convertsPostgresSchemeWithExplicitPortAndQuery() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DATABASE_URL", "postgres://user:secret@db.host.internal:5433/appdb?sslmode=require");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://db.host.internal:5433/appdb?sslmode=require",
                env.getProperty("SPRING_DATASOURCE_URL"));
        assertEquals("user", env.getProperty("SPRING_DATASOURCE_USERNAME"));
        assertEquals("secret", env.getProperty("SPRING_DATASOURCE_PASSWORD"));
    }

    @Test
    void doesNotOverrideExplicitSpringDatasourceUrl() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("SPRING_DATASOURCE_URL", "jdbc:postgresql://custom-host:5432/custom_db");
        env.setProperty("DATABASE_URL", "postgres://ignored:ignored@other:5432/other");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://custom-host:5432/custom_db",
                env.getProperty("SPRING_DATASOURCE_URL"));
    }
}
