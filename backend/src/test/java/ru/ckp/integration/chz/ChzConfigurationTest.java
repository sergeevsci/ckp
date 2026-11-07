package ru.ckp.integration.chz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ChzConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ChzConfiguration.class)
            .withBean(ObjectMapper.class, ObjectMapper::new);

    @Test
    void defaultsToMock() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            assertInstanceOf(MockChzGateway.class, context.getBean(ChzGateway.class));
            assertEquals("MOCK", context.getBean(ChzGateway.class).mode());
        });
    }

    @Test
    void liveWithoutConfigurationIsUnavailable() {
        runner.withPropertyValues("ckp.chz.mode=LIVE").run(context -> {
            assertNull(context.getStartupFailure());
            ChzGateway gateway = context.getBean(ChzGateway.class);
            assertInstanceOf(TrueApiChzGateway.class, gateway);
            assertEquals("LIVE", gateway.mode());
            assertEquals("UNAVAILABLE", gateway.check(new AccessContext(UUID.randomUUID(), "7701234567"),
                    List.of(MockChzGatewayTest.query("DEMO0001"))).getFirst().outcome());
        });
    }

    @Test
    void liveWithEndpointButEmptyDefaultCredentialResolverMakesNoRequest() {
        runner.withPropertyValues("ckp.chz.mode=LIVE", "ckp.chz.base-url=https://true-api.invalid/api/v3/true-api/")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    CodeEvidence result = context.getBean(ChzGateway.class)
                            .check(new AccessContext(UUID.randomUUID(), "7701234567"),
                                    List.of(MockChzGatewayTest.query("DEMO0001"))).getFirst();
                    assertEquals("UNAVAILABLE", result.outcome());
                    assertEquals("CHZ_AUTH_UNAVAILABLE", result.reason());
                });
    }

    @Test
    void acceptsApplicationProvidedTenantAwareTokenProvider() {
        TokenProvider tokens = mock(TokenProvider.class);
        when(tokens.token(any())).thenThrow(new ChzAuthenticationException("not-configured", false));
        runner.withBean(TokenProvider.class, () -> tokens)
                .withPropertyValues("ckp.chz.mode=LIVE", "ckp.chz.base-url=https://true-api.invalid/api/v3/true-api/")
                .run(context -> {
                    AccessContext tenant = new AccessContext(UUID.randomUUID(), "7701234567");
                    assertEquals("UNAVAILABLE", context.getBean(ChzGateway.class)
                            .check(tenant, List.of(MockChzGatewayTest.query("DEMO0001"))).getFirst().outcome());
                    verify(tokens).token(tenant);
                });
    }

    @Test
    void invalidModeDoesNotSilentlyFallBackToMock() {
        runner.withPropertyValues("ckp.chz.mode=TYPO").run(context -> assertNotNull(context.getStartupFailure()));
    }
}
