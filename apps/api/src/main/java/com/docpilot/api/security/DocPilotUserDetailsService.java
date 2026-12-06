package com.docpilot.api.security;

import com.docpilot.domain.User;
import com.docpilot.persistence.UserRepository;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Loads accounts from the {@code users} table for password login. Spring Security's DaoAuthenticationProvider uses
 * it, which also hides unknown emails (same error and a dummy hash check, so timing does not reveal accounts).
 */
@Service
public class DocPilotUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;

    public DocPilotUserDetailsService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String email) {
        String normalized;
        try {
            normalized = User.normalizeEmail(email);
        } catch (IllegalArgumentException e) {
            throw new UsernameNotFoundException("Invalid email");
        }
        return userRepository.findByEmail(normalized)
                .map(DocPilotUserDetails::of)
                .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    /** An account as Spring Security sees it during login. */
    public record DocPilotUserDetails(UUID id, String email, String passwordHash, boolean enabled,
                                      List<GrantedAuthority> authorities) implements UserDetails {

        static DocPilotUserDetails of(User user) {
            return new DocPilotUserDetails(user.getId(), user.getEmail(), user.getPasswordHash(), user.isEnabled(),
                    user.getRole().grantedRoles().stream()
                            .<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList());
        }

        @Override
        public Collection<? extends GrantedAuthority> getAuthorities() {
            return authorities;
        }

        @Override
        public String getPassword() {
            return passwordHash;
        }

        @Override
        public String getUsername() {
            return email;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public String toString() {
            return "DocPilotUserDetails[" + id + ", " + email + "]";
        }
    }
}
