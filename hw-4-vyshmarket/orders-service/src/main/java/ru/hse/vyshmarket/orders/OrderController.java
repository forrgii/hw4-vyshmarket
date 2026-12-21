package ru.hse.vyshmarket.orders;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hse.vyshmarket.contract.OrderView;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/orders")
public final class OrderController {
    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    public ResponseEntity<OrderView> create(@RequestHeader("X-User-Id") String userId,
                                            @RequestBody CreateOrderRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Требуется JSON с суммой и описанием заказа.");
        }
        OrderView order = orders.create(uuid(userId), request.amount(), request.description());
        return ResponseEntity.accepted().location(URI.create("/orders/" + order.id())).body(order);
    }

    @GetMapping
    public List<OrderView> list(@RequestHeader("X-User-Id") String userId) {
        return orders.list(uuid(userId));
    }

    @GetMapping("/{id}")
    public OrderView find(@RequestHeader("X-User-Id") String userId, @PathVariable("id") String id) {
        return orders.find(uuid(userId), uuid(id));
    }

    private static UUID uuid(String raw) {
        try {
            UUID parsed = UUID.fromString(raw);
            if (!parsed.toString().equalsIgnoreCase(raw)) {
                throw new IllegalArgumentException("Неканонический UUID.");
            }
            return parsed;
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Идентификаторы пользователя и заказа должны быть UUID.");
        }
    }

    public record CreateOrderRequest(BigDecimal amount, String description) {
    }
}
