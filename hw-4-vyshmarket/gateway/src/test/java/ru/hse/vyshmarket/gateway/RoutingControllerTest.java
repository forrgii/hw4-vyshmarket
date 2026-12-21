package ru.hse.vyshmarket.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RoutingControllerTest {
    private HttpServer server;
    @AfterEach void close() { if (server != null) server.stop(0); }

    @Test
    void forwardsBodyAndUserAndPreservesAsyncResponseAndLocation() throws Exception {
        var seen = new AtomicReference<String>();
        start("/orders", exchange -> {
            seen.set(exchange.getRequestHeaders().getFirst("X-User-Id") + ":" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("Location", "/orders/example");
            byte[] body = "{\"status\":\"NEW\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(202, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        mvc().perform(post("/orders").header("X-User-Id", "user").contentType("application/json").content("{\"amount\":12.34}"))
                .andExpect(status().isAccepted()).andExpect(header().string("Location", "/orders/example"))
                .andExpect(jsonPath("$.status").value("NEW"));
        assertEquals("user:{\"amount\":12.34}", seen.get());
    }

    @Test
    void preservesBusinessErrorWithoutInterpretingIt() throws Exception {
        start("/accounts", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            byte[] body = "{\"code\":\"ACCOUNT_EXISTS\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(409, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        mvc().perform(post("/accounts").header("X-User-Id", "user"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ACCOUNT_EXISTS"));
    }

    @Test
    void unavailableServiceReturnsStructured503() throws Exception {
        start("/orders", exchange -> exchange.close());
        int port = server.getAddress().getPort(); server.stop(0); server = null;
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new RoutingController("http://127.0.0.1:" + port, "http://127.0.0.1:" + port))
                .setControllerAdvice(new GatewayErrors()).build();
        mvc.perform(get("/orders")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    private void start(String path, com.sun.net.httpserver.HttpHandler handler) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, handler); server.start();
    }

    private MockMvc mvc() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        return MockMvcBuilders.standaloneSetup(new RoutingController(url, url)).setControllerAdvice(new GatewayErrors()).build();
    }
}
