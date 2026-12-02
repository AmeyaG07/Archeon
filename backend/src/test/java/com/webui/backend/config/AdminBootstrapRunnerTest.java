package com.webui.backend.config;

import com.webui.backend.model.UserEntity;
import com.webui.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminBootstrapRunnerTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @InjectMocks
    private AdminBootstrapRunner runner;

    @Test
    void skipsWhenEnvVarsMissing() {
        ReflectionTestUtils.setField(runner, "bootstrapUsername", "");
        ReflectionTestUtils.setField(runner, "bootstrapPassword", "");

        runner.run();

        verifyNoInteractions(userRepository, passwordEncoder);
    }

    @Test
    void createsAdminWhenConfiguredAndNotPresent() {
        ReflectionTestUtils.setField(runner, "bootstrapUsername", "archeon_admin");
        ReflectionTestUtils.setField(runner, "bootstrapPassword", "StrongPass!2026");
        ReflectionTestUtils.setField(runner, "bootstrapFullName", "Ar. Mandar Bhalekar");

        when(userRepository.existsByUsername("archeon_admin")).thenReturn(false);
        when(passwordEncoder.encode("StrongPass!2026")).thenReturn("bcrypt_hash");

        runner.run();

        ArgumentCaptor<UserEntity> captor = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(captor.capture());
        UserEntity saved = captor.getValue();
        assertEquals("archeon_admin", saved.getUsername());
        assertEquals("bcrypt_hash", saved.getPassword());
        assertEquals("ROLE_ADMIN", saved.getRole());
        assertEquals("ACTIVE", saved.getStatus());
        assertTrue(saved.isEnabled());
    }

    @Test
    void doesNotOverwriteExistingUser() {
        ReflectionTestUtils.setField(runner, "bootstrapUsername", "archeon_admin");
        ReflectionTestUtils.setField(runner, "bootstrapPassword", "StrongPass!2026");

        when(userRepository.existsByUsername("archeon_admin")).thenReturn(true);

        runner.run();

        verify(userRepository, never()).save(any());
    }
}
