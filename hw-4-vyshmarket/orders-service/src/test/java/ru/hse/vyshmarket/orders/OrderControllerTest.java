package ru.hse.vyshmarket.orders;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hse.vyshmarket.contract.OrderStatus;
import ru.hse.vyshmarket.contract.OrderView;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderControllerTest {
    private OrderService orders;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        orders = mock(OrderService.class);
        mvc = MockMvcBuilders.standaloneSetup(new OrderController(orders))
                .setControllerAdvice(new OrderExceptionHandler(Clock.systemUTC())).build();
    }

    @Test
    void responds202WithNewOrderAndLocation() throws Exception {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        when(orders.create(eq(user), eq(new BigDecimal("3.50")), eq("Книга")))
                .thenReturn(new OrderView(id, user, new BigDecimal("3.50"), "Книга", OrderStatus.NEW, null, now, now));
        mvc.perform(post("/orders").header("X-User-Id", user).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":3.50,\"description\":\"Книга\"}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", "/orders/" + id))
                .andExpect(jsonPath("$.status").value("NEW"));
    }

    @Test
    void rejectsMissingHeaderAndNoncanonicalIdsBeforeServiceCall() throws Exception {
        mvc.perform(get("/orders")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/orders").header("X-User-Id", "1-1-1-1-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/orders/not-a-uuid").header("X-User-Id", UUID.randomUUID()))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(orders);
    }

    @Test
    void returnsNotFoundForInvisibleOrderAnd503ForDatabaseOutage() throws Exception {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(orders.find(user, id)).thenThrow(new OrderNotFound());
        mvc.perform(get("/orders/{id}", id).header("X-User-Id", user))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        when(orders.list(user)).thenThrow(new CannotGetJdbcConnectionException("unavailable"));
        mvc.perform(get("/orders").header("X-User-Id", user))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DATABASE_UNAVAILABLE"));
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        mvc.perform(post("/orders").header("X-User-Id", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":\"not money\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(orders);
    }
}
