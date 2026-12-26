package com.omcodes.seatlock.auth;

import com.omcodes.seatlock.common.exception.AuthenticationFailedException;
import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.InvalidRequestException;
import com.omcodes.seatlock.common.persistence.ConstraintViolations;
import com.omcodes.seatlock.user.Role;
import com.omcodes.seatlock.user.User;
import com.omcodes.seatlock.user.UserRepository;
import com.omcodes.seatlock.user.UserResponse;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int BCRYPT_MAX_BYTES = 72;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String dummyHash;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       TokenService tokenService,
                       PlatformTransactionManager transactionManager,
                       Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    public UserResponse register(String rawEmail, String rawPassword) {
        String email = normalize(rawEmail);
        if (rawPassword == null || rawPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new InvalidRequestException("Password must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        if (tooLong(rawPassword)) {
            throw new InvalidRequestException("Password must be at most " + BCRYPT_MAX_BYTES + " bytes");
        }

        String hash = passwordEncoder.encode(rawPassword);

        try {
            User saved = tx.execute(status -> {
                if (userRepository.existsByEmail(email)) {
                    throw new ConflictException("Email is already registered");
                }
                return userRepository.saveAndFlush(new User(email, hash, Role.ATTENDEE, clock.instant()));
            });
            return UserResponse.from(saved);
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw new ConflictException("Email is already registered");
            }
            throw e;
        }
    }

    public TokenResponse login(String rawEmail, String rawPassword) {
        String email = normalize(rawEmail);
        if (rawPassword == null || tooLong(rawPassword)) {
            throw new AuthenticationFailedException();
        }

        User user = userRepository.findByEmail(email).orElse(null);
        boolean matches = passwordEncoder.matches(rawPassword, user != null ? user.getPasswordHash() : dummyHash);
        if (user == null || !matches) {
            throw new AuthenticationFailedException();
        }
        return tokenService.issue(user);
    }

    private static String normalize(String email) {
        if (email == null || email.isBlank()) {
            throw new InvalidRequestException("Email is required");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean tooLong(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES;
    }
}