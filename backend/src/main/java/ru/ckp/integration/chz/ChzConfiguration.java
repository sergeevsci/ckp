package ru.ckp.integration.chz;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MOCK is the default. LIVE requires a server-configured base URL and a resolver/signer bean
 * (or a tenant-aware TokenProvider bean). The default resolver has no credentials.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ChzProperties.class)
public class ChzConfiguration {
    @Bean
    public ChzGateway chzGateway(ChzProperties properties, ObjectMapper mapper,
                                ObjectProvider<TokenProvider> tokenProviders,
                                ObjectProvider<TenantCredentialResolver> credentialResolvers,
                                ObjectProvider<ChzSigner> signers) {
        if (properties.mode() == ChzProperties.Mode.MOCK) {
            return new MockChzGateway();
        }
        TrueApiTransport transport = new TrueApiTransport(properties, false);
        TokenProvider tokens = tokenProviders.getIfAvailable(() -> new TrueApiTokenProvider(transport,
                mapper, credentialResolvers.getIfAvailable(() -> organizationId -> Optional.empty()),
                signers.getIfAvailable(() -> (context, credentials, challenge) -> {
                    throw new ChzAuthenticationException("CHZ_SIGNER_NOT_CONFIGURED", false);
                })));
        return new TrueApiChzGateway(transport, mapper, tokens);
    }
}
