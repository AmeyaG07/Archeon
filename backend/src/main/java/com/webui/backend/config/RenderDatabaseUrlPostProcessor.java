package com.webui.backend.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Converts standard PaaS PostgreSQL connection strings (DATABASE_URL like
 * postgres://user:pass@host:5432/db rendered by Render / Heroku / Railway)
 * into Spring Datasource properties when SPRING_DATASOURCE_URL is not set.
 */
public class RenderDatabaseUrlPostProcessor implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String explicitJdbcUrl = environment.getProperty("SPRING_DATASOURCE_URL");
        if (StringUtils.hasText(explicitJdbcUrl)) {
            return;
        }

        String databaseUrl = environment.getProperty("DATABASE_URL");
        if (!StringUtils.hasText(databaseUrl)) {
            return;
        }

        String trimmed = databaseUrl.trim();
        if (!trimmed.startsWith("postgres://") && !trimmed.startsWith("postgresql://")) {
            return;
        }

        try {
            String normalized = trimmed.startsWith("postgres://")
                    ? "postgresql://" + trimmed.substring("postgres://".length())
                    : trimmed;
            URI uri = URI.create(normalized);
            String host = uri.getHost();
            if (!StringUtils.hasText(host)) {
                return;
            }
            int port = uri.getPort() > 0 ? uri.getPort() : 5432;
            String path = uri.getPath() != null ? uri.getPath() : "";
            String dbName = path.startsWith("/") ? path.substring(1) : path;
            String query = StringUtils.hasText(uri.getRawQuery()) ? "?" + uri.getRawQuery() : "";

            Map<String, Object> props = new HashMap<>();
            props.put("SPRING_DATASOURCE_URL", "jdbc:postgresql://" + host + ":" + port + "/" + dbName + query);
            props.put("SPRING_DATASOURCE_DRIVER", "org.postgresql.Driver");

            String userInfo = uri.getRawUserInfo();
            if (StringUtils.hasText(userInfo)) {
                int colon = userInfo.indexOf(':');
                String rawUser = colon >= 0 ? userInfo.substring(0, colon) : userInfo;
                String rawPass = colon >= 0 ? userInfo.substring(colon + 1) : "";
                props.put("SPRING_DATASOURCE_USERNAME", URLDecoder.decode(rawUser, StandardCharsets.UTF_8));
                props.put("SPRING_DATASOURCE_PASSWORD", URLDecoder.decode(rawPass, StandardCharsets.UTF_8));
            }

            environment.getPropertySources().addFirst(new MapPropertySource("renderDatabaseUrl", props));
        } catch (IllegalArgumentException ignored) {
            // Fall through cleanly if DATABASE_URL cannot be parsed as URI
        }
    }
}
