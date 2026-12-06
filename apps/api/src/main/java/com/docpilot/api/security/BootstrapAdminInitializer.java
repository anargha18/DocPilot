package com.docpilot.api.security;

import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.persistence.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the first administrator from {@code docpilot.security.bootstrap-admin.*} (environment variables
 * {@code DOCPILOT_BOOTSTRAP_ADMIN_EMAIL} / {@code DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD}) when no account with that email
 * exists. There is no default admin and no default password (F-11). Existing accounts are never changed, so the
 * password can be rotated by other means without the environment resetting it.
 */
@Slf4j
@Component
public class BootstrapAdminInitializer implements ApplicationRunner {

    private final DocPilotSecurityProperties properties;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactionTemplate;

    public BootstrapAdminInitializer(DocPilotSecurityProperties properties, UserRepository userRepository,
                                     PasswordEncoder passwordEncoder, PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        DocPilotSecurityProperties.BootstrapAdmin admin = properties.bootstrapAdmin();
        if (!admin.isConfigured()) {
            log.info("No bootstrap admin configured (DOCPILOT_BOOTSTRAP_ADMIN_EMAIL / _PASSWORD)");
            return;
        }
        String email = User.normalizeEmail(admin.email());
        try {
            PasswordPolicy.validate(admin.password());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Bootstrap admin password rejected: " + e.getMessage(), e);
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                userRepository.findByEmail(email).ifPresentOrElse(
                        existing -> {
                            if (!existing.isAdmin()) {
                                log.warn("Bootstrap admin email [{}] belongs to an existing non-admin account; "
                                        + "left unchanged", email);
                            }
                        },
                        () -> {
                            User created = userRepository.save(User.register(email,
                                    passwordEncoder.encode(admin.password()), "Administrator", UserRole.ADMIN));
                            log.info("Created bootstrap admin [{}] ({})", created.getId(), email);
                        });
            });
        } catch (DataIntegrityViolationException e) {
            // Another API instance created it at the same time
            log.info("Bootstrap admin [{}] was created by another instance", email);
        }
    }
}
