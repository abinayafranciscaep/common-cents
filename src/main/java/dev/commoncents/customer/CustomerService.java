package dev.commoncents.customer;

import dev.commoncents.common.ApiException;
import dev.commoncents.common.Ids;
import dev.commoncents.webhook.OutboxService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class CustomerService {

    public record CreateCustomerRequest(String displayName, String email) {}

    private static final RowMapper<Customer> ROW = (rs, i) -> new Customer(
            rs.getString("id"),
            rs.getString("display_name"),
            rs.getString("email"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;
    private final OutboxService outbox;

    public CustomerService(JdbcTemplate jdbc, OutboxService outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    @Transactional
    public Customer create(CreateCustomerRequest request) {
        if (request == null || request.displayName() == null || request.displayName().isBlank()) {
            throw ApiException.badRequest("parameter_missing", "display_name is required");
        }
        if (request.displayName().length() > 200) {
            throw ApiException.badRequest("parameter_invalid", "display_name must be at most 200 characters");
        }
        if (request.email() != null && !request.email().contains("@")) {
            throw ApiException.badRequest("parameter_invalid", "email is not valid");
        }
        String id = Ids.newId("cus");
        Customer customer = jdbc.queryForObject(
                "INSERT INTO customers (id, display_name, email) VALUES (?, ?, ?) "
                        + "RETURNING id, display_name, email, created_at",
                ROW, id, request.displayName().trim(), request.email());
        outbox.publish("customer.created", customer);
        return customer;
    }

    public Customer get(String id) {
        List<Customer> rows = jdbc.query(
                "SELECT id, display_name, email, created_at FROM customers WHERE id = ?", ROW, id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("customer", id);
        }
        return rows.get(0);
    }
}
