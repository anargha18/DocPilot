package com.docpilot.api.testsupport;

import com.docpilot.domain.UserRole;
import org.springframework.security.test.context.support.WithSecurityContext;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Runs a test as a real account: the user is created in the test database if missing (so documents can reference
 * it as owner) and authenticated with a JWT authentication like the resource server would produce.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@WithSecurityContext(factory = WithDocPilotUserSecurityContextFactory.class)
public @interface WithDocPilotUser {

    /** Email of the account. */
    String value() default TestUsers.DEFAULT_EMAIL;

    UserRole role() default UserRole.USER;
}
