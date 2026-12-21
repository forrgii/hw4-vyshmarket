package ru.hse.vyshmarket.gateway;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.Duration;

@RestController
public class RoutingController {
    private final RestClient orders;
    private final RestClient payments;

    public RoutingController(@Value("${app.orders-url}") String ordersUrl,
                             @Value("${app.payments-url}") String paymentsUrl) {
        orders = client(ordersUrl);
        payments = client(paymentsUrl);
    }

    @GetMapping({"/accounts/balance", "/orders", "/orders/{id}"})
    public ResponseEntity<byte[]> get(HttpServletRequest request) {
        return forward(request, null);
    }

    @PostMapping({"/accounts", "/accounts/topups", "/orders"})
    public ResponseEntity<byte[]> post(HttpServletRequest request, @RequestBody(required = false) byte[] body) {
        return forward(request, body);
    }

    private ResponseEntity<byte[]> forward(HttpServletRequest request, byte[] body) {
        RestClient target = request.getRequestURI().startsWith("/accounts") ? payments : orders;
        var outgoing = target.method(HttpMethod.valueOf(request.getMethod())).uri(request.getRequestURI());
        String userId = request.getHeader("X-User-Id");
        if (userId != null) outgoing.header("X-User-Id", userId);
        String contentType = request.getContentType();
        if (contentType != null) outgoing.header(HttpHeaders.CONTENT_TYPE, contentType);
        if (body != null) outgoing.body(body);
        return outgoing.exchange((sent, received) -> {
            var headers = new HttpHeaders();
            if (received.getHeaders().getContentType() != null) headers.setContentType(received.getHeaders().getContentType());
            if (received.getHeaders().getLocation() != null) headers.setLocation(received.getHeaders().getLocation());
            return ResponseEntity.status(received.getStatusCode()).headers(headers).body(received.getBody().readAllBytes());
        });
    }

    private static RestClient client(String url) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().baseUrl(url).requestFactory(requestFactory).build();
    }
}
