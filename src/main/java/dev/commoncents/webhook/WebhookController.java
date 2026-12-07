package dev.commoncents.webhook;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class WebhookController {

    public record CreateEndpointRequest(String url) {}

    private final WebhookEndpointService endpoints;

    public WebhookController(WebhookEndpointService endpoints) {
        this.endpoints = endpoints;
    }

    @PostMapping("/v1/webhook_endpoints")
    public ResponseEntity<WebhookEndpointService.CreatedEndpoint> create(@RequestBody CreateEndpointRequest request) {
        return ResponseEntity.status(201).body(endpoints.create(request.url()));
    }

    @GetMapping("/v1/webhook_deliveries")
    public List<WebhookEndpointService.Delivery> deliveries(
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return endpoints.recentDeliveries(Math.max(1, Math.min(limit, 100)));
    }
}
