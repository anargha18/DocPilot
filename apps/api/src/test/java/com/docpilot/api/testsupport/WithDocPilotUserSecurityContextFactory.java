package com.docpilot.api.testsupport;

import com.docpilot.domain.User;
import com.docpilot.persistence.UserRepository;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithSecurityContextFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Creates (or reuses) the account in the test database and authenticates as it. */
public class WithDocPilotUserSecurityContextFactory implements WithSecurityContextFactory<WithDocPilotUser> {

    private final UserRepository userRepository;
    private final TransactionTemplate transactionTemplate;

    public WithDocPilotUserSecurityContextFactory(UserRepository userRepository,
                                                  PlatformTransactionManager transactionManager) {
        this.userRepository = userRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public SecurityContext createSecurityContext(WithDocPilotUser annotation) {
        String email = User.normalizeEmail(annotation.value());
        User user = transactionTemplate.execute(status -> userRepository.findByEmail(email)
                .orElseGet(() -> userRepository.save(User.register(email, TestUsers.UNUSABLE_HASH, null,
                        annotation.role()))));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(TestUsers.authentication(user));
        return context;
    }
}
