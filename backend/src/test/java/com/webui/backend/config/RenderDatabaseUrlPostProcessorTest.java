package com.webui.backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RenderDatabaseUrlPostProcessorTest {

    private final RenderDatabaseUrlPostProcessor processor = new RenderDatabaseUrlPostProcessor();

    @Test
    void registeredInSpringFactories() {
        List<String> factoryNames = SpringFactoriesLoader.loadFactoryNames(
                EnvironmentPostProcessor.class, getClass().getClassLoader());
        assertTrue(factoryNames.contains(RenderDatabaseUrlPostProcessor.class.getName()));
    }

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

    @Test
    void convertsNeonConnectionStringAndPsqlSnippetCleanly() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DATABASE_URL",
                "psql 'postgresql://neondb_owner:npg_Secret123@ep-quiet-pine-1234.ap-southeast-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require'");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://ep-quiet-pine-1234.ap-southeast-1.aws.neon.tech:5432/neondb?sslmode=require&reWriteBatchedInserts=true",
                env.getProperty("SPRING_DATASOURCE_URL"));
        assertEquals("neondb_owner", env.getProperty("SPRING_DATASOURCE_USERNAME"));
        assertEquals("npg_Secret123", env.getProperty("SPRING_DATASOURCE_PASSWORD"));
    }

    @Test
    void appendsSslModeRequireAutomaticallyForNeonHosts() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DATABASE_URL",
                "postgresql://neondb_owner:npg_Secret@ep-quiet-pine-1234.us-east-1.aws.neon.tech/neondb");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://ep-quiet-pine-1234.us-east-1.aws.neon.tech:5432/neondb?sslmode=require&reWriteBatchedInserts=true",
                env.getProperty("SPRING_DATASOURCE_URL"));
    }
}
