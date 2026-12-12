package com.capstone.claims;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class AuthAccountService implements UserDetailsService {
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._-]{3,32}");
    private final AuthAccountRepository accounts;
    private final PasswordEncoder encoder;

    AuthAccountService(AuthAccountRepository accounts, PasswordEncoder encoder) {
        this.accounts = accounts;
        this.encoder = encoder;
    }

    void register(String rawUsername, String password, String confirmation) {
        String username = normalize(rawUsername);
        if (username.isEmpty()) throw new IllegalArgumentException("Enter a username.");
        if (!USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException("Use 3–32 letters, numbers, dots, underscores, or hyphens for your username.");
        }
        if (password == null || password.isBlank()) throw new IllegalArgumentException("Enter a password.");
        if (confirmation == null || confirmation.isBlank()) throw new IllegalArgumentException("Confirm your password.");
        if (!password.equals(confirmation)) throw new IllegalArgumentException("The passwords do not match.");
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Use a password of at most 72 bytes. Some characters use more than one byte.");
        }
        if (password.codePointCount(0, password.length()) < 12
                || password.codePoints().noneMatch(Character::isLetter)
                || password.codePoints().noneMatch(Character::isDigit)) {
            throw new IllegalArgumentException("Use at least 12 characters, including a letter and a number.");
        }
        if (accounts.existsById(username)) throw duplicate();

        try {
            accounts.insert(username, encoder.encode(password));
        } catch (DataIntegrityViolationException conflict) {
            // The primary key also protects against simultaneous registrations for the same username.
            if (accounts.existsById(username)) throw duplicate();
            throw conflict;
        }
    }

    @Override
    public UserDetails loadUserByUsername(String rawUsername) {
        String username = normalize(rawUsername);
        if (!USERNAME.matcher(username).matches()) throw new UsernameNotFoundException("Account not found");
        var account = accounts.findById(username)
                .orElseThrow(() -> new UsernameNotFoundException("Account not found"));
        return User.withUsername(account.username()).password(account.passwordHash()).roles("USER").build();
    }

    private static String normalize(String username) {
        return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
    }

    private static ResponseStatusException duplicate() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "That username is already taken.");
    }
}
