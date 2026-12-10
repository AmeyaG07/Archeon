package com.webui.backend.config;

import com.webui.backend.model.UserEntity;
import com.webui.backend.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Safely provisions a single initial administrator user from environment variables
 * (`APP_BOOTSTRAP_ADMIN_USERNAME` and `APP_BOOTSTRAP_ADMIN_PASSWORD`) when demo
 * data seeding is disabled in production deployments.
 */
@Component
public class AdminBootstrapRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Value("${app.bootstrap.admin.username:}")
    private String bootstrapUsername;

    @Value("${app.bootstrap.admin.password:}")
    private String bootstrapPassword;

    @Value("${app.bootstrap.admin.full-name:Ar. Mandar Bhalekar}")
    private String bootstrapFullName;

    @Value("${app.bootstrap.admin.email:dsarcheon@gmail.com}")
    private String bootstrapEmail;

    @Override
    public void run(String... args) {
        if (!StringUtils.hasText(bootstrapUsername) || !StringUtils.hasText(bootstrapPassword)) {
            return;
        }

        String trimmedUsername = bootstrapUsername.trim();
        String trimmedEmail = StringUtils.hasText(bootstrapEmail) ? bootstrapEmail.trim() : null;

        UserEntity existing = userRepository.findByUsername(trimmedUsername).orElse(null);
        if (existing != null) {
            if (!StringUtils.hasText(existing.getEmail()) && trimmedEmail != null
                    && !userRepository.existsByEmailIgnoreCase(trimmedEmail)) {
                existing.setEmail(trimmedEmail);
                userRepository.save(existing);
                log.info("Configured recovery email for administrator user '{}'", trimmedUsername);
            }
            return;
        }

        String resolvedEmail = (trimmedEmail != null && !userRepository.existsByEmailIgnoreCase(trimmedEmail))
                ? trimmedEmail
                : null;

        userRepository.save(UserEntity.builder()
                .username(trimmedUsername)
                .password(passwordEncoder.encode(bootstrapPassword))
                .role("ROLE_ADMIN")
                .fullName(StringUtils.hasText(bootstrapFullName) ? bootstrapFullName.trim() : "Studio Administrator")
                .email(resolvedEmail)
                .status("ACTIVE")
                .enabled(true)
                .tokenVersion(0L)
                .build());

        log.info("Provisioned bootstrap administrator user '{}'", trimmedUsername);
    }
}
