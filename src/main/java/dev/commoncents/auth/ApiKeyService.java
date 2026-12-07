package dev.commoncents.auth;

import dev.commoncents.CommonCentsProperties;
import dev.commoncents.common.Hashing;
import dev.commoncents.common.Ids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Creates and looks up API keys.
 *
 * <p>Only a SHA-256 hash of each key is stored. A plain (unsalted, fast) hash is fine here because
 * keys are 32 random characters, so they cannot be brute-forced the way human passwords can.
 * Slow password hashes such as bcrypt would add latency to every single API call for no benefit.
 */
@Service
public class ApiKeyService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyService.class);
    private static final String KEY_PREFIX = "cc_test_";

    private final JdbcTemplate jdbc;
    private final CommonCentsProperties props;

    public ApiKeyService(JdbcTemplate jdbc, CommonCentsProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /** Result of creating a key: the plain key is returned exactly once and never stored. */
    public record CreatedKey(long id, String key, String prefix, Scope scope) {}

    public CreatedKey create(Scope scope, String label) {
        String key = KEY_PREFIX + Ids.randomString(32);
        return insert(key, scope, label);
    }

    public Optional<ApiKeyPrincipal> authenticate(String presentedKey) {
        if (presentedKey == null || presentedKey.isBlank()) {
            return Optional.empty();
        }
        List<ApiKeyPrincipal> rows = jdbc.query(
                "SELECT id, key_prefix, scope FROM api_keys WHERE key_hash = ? AND revoked_at IS NULL",
                (rs, i) -> new ApiKeyPrincipal(rs.getLong("id"), rs.getString("key_prefix"),
                        Scope.valueOf(rs.getString("scope"))),
                Hashing.sha256Hex(presentedKey));
        return rows.stream().findFirst();
    }

    /** At startup, register the development keys from configuration (if any) so local demos have known keys. */
    @Override
    public void run(ApplicationArguments args) {
        CommonCentsProperties.Dev dev = props.dev();
        if (dev == null) {
            return;
        }
        ensureKey(dev.writeKey(), Scope.WRITE, "dev write key");
        ensureKey(dev.readKey(), Scope.READ, "dev read key");
    }

    private void ensureKey(String key, Scope scope, String label) {
        if (key == null || key.isBlank()) {
            return;
        }
        Integer existing = jdbc.queryForObject(
                "SELECT count(*) FROM api_keys WHERE key_hash = ?", Integer.class, Hashing.sha256Hex(key));
        if (existing != null && existing == 0) {
            insert(key, scope, label);
            log.info("Registered {} with prefix {}", label, prefixOf(key));
        }
    }

    private CreatedKey insert(String key, Scope scope, String label) {
        String prefix = prefixOf(key);
        Long id = jdbc.queryForObject(
                "INSERT INTO api_keys (key_prefix, key_hash, scope, label) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, prefix, Hashing.sha256Hex(key), scope.name(), label);
        return new CreatedKey(id, key, prefix, scope);
    }

    private static String prefixOf(String key) {
        return key.substring(0, Math.min(12, key.length()));
    }
}
