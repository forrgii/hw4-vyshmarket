package ru.hse.vyshmarket.payments;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import ru.hse.vyshmarket.contract.AccountView;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AccountControllerTest {
    private final AccountService service = mock(AccountService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AccountController(service))
            .setControllerAdvice(new PaymentsErrorHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(
                    JsonMapper.builder().addModule(new JavaTimeModule()).build())).build();

    @Test
    void allAccountEndpointsRequireAUuidUserHeader() throws Exception {
        mvc.perform(post("/accounts")).andExpect(status().isBadRequest());
        mvc.perform(post("/accounts/topups").contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/accounts/balance")).andExpect(status().isBadRequest());
        mvc.perform(get("/accounts/balance").header("X-User-Id", "invalid"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }

    @Test
    void accountCreationReturns201AndRubBalance() throws Exception {
        UUID user = UUID.randomUUID();
        when(service.create(user)).thenReturn(new AccountView(user, new BigDecimal("0.00"), "RUB", Instant.now()));
        mvc.perform(post("/accounts").header("X-User-Id", user))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.userId").value(user.toString()))
                .andExpect(jsonPath("$.currency").value("RUB")).andExpect(jsonPath("$.balance").value(0.0));
    }

    @Test
    void failedTransactionCreationOrCommitReturns503ForCreateAndTopup() throws Exception {
        UUID user = UUID.randomUUID();
        for (RuntimeException failure : new RuntimeException[]{
                new CannotCreateTransactionException("database unavailable"),
                new TransactionSystemException("transaction completion failed")}) {
            doThrow(failure).when(service).create(user);
            doThrow(failure).when(service).topUp(user, BigDecimal.ONE);
            mvc.perform(post("/accounts").header("X-User-Id", user))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("DATABASE_UNAVAILABLE"));
            mvc.perform(post("/accounts/topups").header("X-User-Id", user)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("DATABASE_UNAVAILABLE"));
        }
    }
}
