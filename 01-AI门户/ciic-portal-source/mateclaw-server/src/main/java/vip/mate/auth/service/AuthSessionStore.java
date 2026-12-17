package vip.mate.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.util.UUID;

/** Shared, durable revocation state; never persists bearer tokens. No in-memory allow-cache. */
@Service
@RequiredArgsConstructor
public class AuthSessionStore {
    private final JdbcTemplate jdbc;

    public String create(Long userId, long expiresAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO mate_auth_session (id, user_id, expires_at, revoked) VALUES (?, ?, ?, ?)",
                id, userId, expiresAt, false);
        return id;
    }

    public boolean active(String id, Long userId) {
        if (id == null || id.isBlank() || userId == null) return false;
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM mate_auth_session WHERE id = ? AND user_id = ? AND revoked = ? AND expires_at > ?",
                Integer.class, id, userId, false, System.currentTimeMillis());
        return count != null && count == 1;
    }

    /** Never inserts/reactivates a missing or revoked session, including concurrent logout. */
    public boolean extend(String id, Long userId, long expiresAt) {
        return jdbc.update("UPDATE mate_auth_session SET expires_at = ? WHERE id = ? AND user_id = ? AND revoked = ? AND expires_at > ?",
                expiresAt, id, userId, false, System.currentTimeMillis()) == 1;
    }

    public void revoke(String id, Long userId) {
        jdbc.update("UPDATE mate_auth_session SET revoked = ? WHERE id = ? AND user_id = ?", true, id, userId);
    }

    public void revokeAll(Long userId) {
        jdbc.update("UPDATE mate_auth_session SET revoked = ? WHERE user_id = ?", true, userId);
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
    public void cleanupExpired() {
        jdbc.update("DELETE FROM mate_auth_session WHERE expires_at < ?", System.currentTimeMillis());
    }
}
